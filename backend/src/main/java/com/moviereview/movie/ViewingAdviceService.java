package com.moviereview.movie;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 观影建议：把分析数据转成"这部片值不值得看"的结论。
 *
 * ## 为什么需要这一层
 *
 * 在此之前，详情页给的是情感分布饼图、六维雷达图、关键词云、好差评列表。
 * 这些是**分析结果**，不是**决策依据** —— 用户看完还得自己在脑子里加权：
 * "好评 93% 但节奏只有 45 分，我到底该不该看？"
 *
 * 论文开题报告写的是「观众难以快速判断一部影片在剧情、表演、画面、配乐等
 * 具体维度上究竟优劣如何」，落点是**辅助决策**。
 * 只有图表没有结论，这一条就没兑现。
 *
 * ## 设计原则：每句话都必须能追溯到数据
 *
 * 绝不用固定模板+"感觉"生成建议。所有结论都由具体数字推导，
 * 并列出依据让用户判断该信几分：
 * - 结论来自好评率 + 样本量
 * - 亮点/短板来自六维分数与全片均分的差距（用已平滑的分数，不用原始计数）
 * - 可信度来自样本量与评价分歧程度
 *
 * ## 为什么不做"推荐指数 8.7 分"这类单一数字
 *
 * 单一分数把"好评率""样本量""维度分歧"糊成一个数，用户无法反驳也无法理解。
 * 本项目一贯原则是**暴露依据而不是替用户决定**（同「不能只报 micro-average」）。
 */
@Service
@RequiredArgsConstructor
public class ViewingAdviceService {

    /** 低于这个样本量，任何结论都不可靠，只能提示样本不足。 */
    private static final int MIN_SAMPLES_FOR_ADVICE = 10;

    /** 某维度样本少于这个数时不单独点名 —— 3 条样本得出的"亮点"会误导人。 */
    private static final int MIN_ASPECT_SAMPLES = 3;

    /** 维度分数与全片均分差距超过这个值，才值得单独点名。 */
    private static final double NOTABLE_GAP = 8.0;

    /**
     * 生成观影建议。
     *
     * @param dist    情感分布（positive/neutral/negative 计数）
     * @param aspects 六维分析结果，每个是 /analyze 接口里的原始 Map
     */
    public Map<String, Object> advice(Map<String, Integer> dist,
                                      Map<String, Map<String, Object>> aspects) {
        int positive = dist.getOrDefault("positive", 0);
        int neutral = dist.getOrDefault("neutral", 0);
        int negative = dist.getOrDefault("negative", 0);
        int total = positive + neutral + negative;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sampleCount", total);
        out.put("scoring", "维度分数为贝叶斯平滑后的好评度（0-100），"
                + "小样本会向 50 分收缩，避免 2 条评论就判死一个维度");

        if (total == 0) {
            out.put("verdict", "INSUFFICIENT");
            out.put("headline", "暂无评论，无法给出观影建议");
            out.put("confidence", "NONE");
            out.put("confidenceNote", "没有可用于分析的评论数据");
            out.put("reasons", List.of());
            out.put("highlights", List.of());
            out.put("weakPoints", List.of());
            out.put("audience", List.of());
            return out;
        }

        double positiveRate = (double) positive / total;
        double negativeRate = (double) negative / total;

        // ========== 结论 ==========
        String verdict;
        String headline;
        if (total < MIN_SAMPLES_FOR_ADVICE) {
            verdict = "INSUFFICIENT";
            headline = "仅 " + total + " 条评论，样本太少，以下仅供参考";
        } else if (positiveRate >= 0.75) {
            verdict = "RECOMMENDED";
            headline = "值得一看：约 " + pct(positiveRate) + " 的观众给了好评";
        } else if (positiveRate >= 0.55) {
            verdict = "MIXED";
            headline = "口碑分歧：好评 " + pct(positiveRate)
                    + "、差评 " + pct(negativeRate) + "，取决于你看重什么";
        } else {
            verdict = "NOT_RECOMMENDED";
            headline = "不太推荐：好评仅 " + pct(positiveRate);
        }
        out.put("verdict", verdict);
        out.put("headline", headline);

        // ========== 可信度：让用户知道该信几分 ==========
        String confidence;
        String confidenceNote;
        if (total < MIN_SAMPLES_FOR_ADVICE) {
            confidence = "LOW";
            confidenceNote = "样本 " + total + " 条，少于 " + MIN_SAMPLES_FOR_ADVICE
                    + " 条时统计意义有限";
        } else if (positiveRate >= 0.5 && negativeRate >= 0.3) {
            confidence = "MEDIUM";
            confidenceNote = "评价分歧明显（好评 " + pct(positiveRate)
                    + " / 差评 " + pct(negativeRate) + "），只看总分容易误判";
        } else {
            confidence = "HIGH";
            confidenceNote = "样本 " + total + " 条，评价倾向集中，结论较稳定";
        }
        out.put("confidence", confidence);
        out.put("confidenceNote", confidenceNote);

        // ========== 依据 ==========
        List<String> reasons = new ArrayList<>();
        reasons.add("共 " + total + " 条评论：好评 " + positive + "（"
                + pct((double) positive / total) + "）、中性 " + neutral
                + "、差评 " + negative + "（" + pct((double) negative / total) + "）");

        // ========== 亮点与短板：来自平滑后的六维分数 ==========
        //
        // ⚠️ 不能按 `mentioned` 字段过滤 —— movieAspects 返回的 Map 里**没有**这个键
        // （它只有 sampleCount / smoothedScore / positiveCount 等）。
        // 第一版写了 `Boolean.TRUE.equals(a.get("mentioned"))`，结果取到 null 全被跳过，
        // 所有电影都掉进"各方面均衡"的分支，均分恒为 50.0 ——
        // 看起来是"没有突出维度"，实际是**一条数据都没读到**。
        // 这类"过滤条件永远为假"的 bug 不会报错，只会让结果安静地变成默认值。
        //
        // 正确判据是 sampleCount > 0：有样本就说明该维度被提及过。
        List<Map<String, Object>> scored = new ArrayList<>();
        double sum = 0;
        for (Map.Entry<String, Map<String, Object>> e : aspects.entrySet()) {
            Map<String, Object> a = e.getValue();
            if (a == null) continue;
            int samples = toInt(a.get("sampleCount"));
            if (samples < MIN_ASPECT_SAMPLES) continue;
            double score = toDouble(a.get("smoothedScore"));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("aspect", e.getKey());
            row.put("score", Math.round(score * 10) / 10.0);
            row.put("samples", samples);
            scored.add(row);
            sum += score;
        }
        double avg = scored.isEmpty() ? 50 : sum / scored.size();

        // 维度数从实际数据里取，不要硬编码「六维」。
        //
        // 这段文案会直接显示给用户，而 AnalysisService.DISPLAYED_ASPECTS 已经因为
        // 「台词」每部中位仅 2 条把它从展示里摘掉了，接口只返回五个维度。
        // 从前这里写死「六维」，用户看到的是「六个维度合计只有 12 条」，
        // 但页面上只有五行 —— 文案与数据对不上，答辩时会被当场问住。
        String dimCountCn = cnCount(aspects.size()) + "维";

        List<Map<String, Object>> highlights = new ArrayList<>();
        List<Map<String, Object>> weakPoints = new ArrayList<>();
        for (Map<String, Object> s : scored) {
            double score = ((Number) s.get("score")).doubleValue();
            // 判据只用「与均分的差距」，不再叠加绝对分数门槛。
            //
            // 原来写的是 `score <= 45 && avg - score >= GAP`，这个双重条件太严：
            // 实测「房间」的配乐 53.8 分、比均分 67.3 低 13.5 分，
            // 明显是短板却没被判出来 —— 因为它没跌破 45。
            // 而对一部整体高分的片（均分 75+），60 分的维度其实是明显拖后腿的，
            // 用绝对线会全部漏掉。相对差距才是"这个维度相对其他维度弱"的正解。
            if (score - avg >= NOTABLE_GAP) {
                highlights.add(s);
            } else if (avg - score >= NOTABLE_GAP) {
                weakPoints.add(s);
            }
        }
        highlights.sort((a, b) -> Double.compare(
                ((Number) b.get("score")).doubleValue(),
                ((Number) a.get("score")).doubleValue()));
        weakPoints.sort((a, b) -> Double.compare(
                ((Number) a.get("score")).doubleValue(),
                ((Number) b.get("score")).doubleValue()));

        out.put("highlights", highlights);
        out.put("weakPoints", weakPoints);
        out.put("aspectAverage", Math.round(avg * 10) / 10.0);

        if (!highlights.isEmpty()) {
            Map<String, Object> top = highlights.get(0);
            reasons.add("最强项是「" + top.get("aspect") + "」，"
                    + top.get("score") + " 分（" + top.get("samples") + " 条相关评论）");
        }
        if (!weakPoints.isEmpty()) {
            Map<String, Object> worst = weakPoints.get(0);
            reasons.add("最弱项是「" + worst.get("aspect") + "」，"
                    + worst.get("score") + " 分（" + worst.get("samples") + " 条相关评论）");
        }
        if (highlights.isEmpty() && weakPoints.isEmpty() && !scored.isEmpty()) {
            // ⚠️ 必须区分"真的均衡"和"压根没抓到几个方面"。
            //
            // 实测踩到：玩具总动员3 好评率 94%，但六维分数全在 41–52 之间、
            // 一个亮点都点不出来。原因不是"各方面都平庸"，
            // 而是这部片的影评都在写"感动""经典""童年"，没出现"剧情""演技"这些锚点词，
            // 方面样本只有 1–9 条 —— 分数被贝叶斯平滑拉回 50 的先验值了。
            //
            // 这是本项目实测过的隐式方面漏检（检出率 10.5%）的直接后果。
            // 如果只报"均衡"，用户会以为分析做完了、这片子各方面都一般，
            // 而真相是"我们没看懂这些评论在夸哪一方面"。
            // 宁可说清楚"没抓到"，也不要给一个看起来完整、实则空洞的结论。
            int totalSamples = 0;
            for (Map<String, Object> s : scored) {
                totalSamples += ((Number) s.get("samples")).intValue();
            }
            if (totalSamples < 30) {
                reasons.add(dimCountCn + "分数接近（均分 " + Math.round(avg) + "），"
                        + "但" + dimCountCn + "合计只有 " + totalSamples
                        + " 条命中评论 —— 这条评论大多在谈观感而非具体维度，"
                        + "影视黑话与隐式表达（如「太拖了」不出现「节奏」二字）是已知短板，"
                        + "因此维度分析参考价值有限，建议以整体好评率为主");
            } else {
                reasons.add(dimCountCn + "分数接近（均分 " + Math.round(avg) + "），没有明显强项或短板");
            }
        }

        // ========== 适合人群：从亮点/短板推导 ==========
        List<String> audience = new ArrayList<>();
        for (Map<String, Object> h : highlights) {
            audience.add("在意「" + h.get("aspect") + "」的观众会比较满意");
        }
        for (Map<String, Object> w : weakPoints) {
            audience.add("对「" + w.get("aspect") + "」要求高的观众建议谨慎");
        }
        if (audience.isEmpty()) {
            int totalSamples = 0;
            for (Map<String, Object> s : scored) {
                totalSamples += ((Number) s.get("samples")).intValue();
            }
            // 与 reasons 里同一个判断：样本太少时不能说"均衡"，
            // 那等于把"没抓到"说成"没有问题"
            if (totalSamples < 30) {
                audience.add("评论多在谈整体观感、少谈具体维度，"
                        + "建议直接看下方好评率与代表评论来判断是否符合口味");
            } else {
                audience.add("各方面评价均衡，适合不特别挑维度的观众");
            }
        }
        out.put("audience", audience);
        out.put("reasons", reasons);
        out.put("dataSource", "基于 " + total + " 条影评的方面级情感分析；"
                + "结论由好评率与" + dimCountCn + "分数推导，未使用黑盒推荐算法");
        return out;
    }

    private static int toInt(Object v) {
        return v instanceof Number n ? n.intValue() : 0;
    }

    /** 维度数的中文写法（三→三，四→四，五→五）。超出常用范围就退回阿拉伯数字。 */
    private static String cnCount(int n) {
        return switch (n) {
            case 1 -> "一";
            case 2 -> "两";
            case 3 -> "三";
            case 4 -> "四";
            case 5 -> "五";
            case 6 -> "六";
            case 7 -> "七";
            case 8 -> "八";
            case 9 -> "九";
            case 10 -> "十";
            default -> String.valueOf(n);
        };
    }

    private static double toDouble(Object v) {
        return v instanceof Number n ? n.doubleValue() : 0;
    }

    private static String pct(double v) {
        return Math.round(v * 100) + "%";
    }
}
