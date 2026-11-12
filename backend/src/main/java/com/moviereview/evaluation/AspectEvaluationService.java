package com.moviereview.evaluation;

import com.moviereview.aspect.AspectAnalyzer;
import com.moviereview.aspect.AspectResult;
import com.moviereview.sentiment.AnalyzerRegistry;
import com.moviereview.sentiment.SentimentAnalyzer;
import com.moviereview.sentiment.SentimentPolarity;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 方面级评测：在人工复核过的标注集上算 per-aspect P/R/F1。
 *
 * ## 为什么要两种口径
 *
 * 方面级评测有个绕不开的判定问题：UNMENTIONED 算不算一个类别？
 *
 * 1. **检出+极性口径（strict）**
 *    只看双方都认为「该方面被提及」的样本，比较极性是否一致。
 *    回答的问题：「当系统认为在评价剧情时，它的极性判断有多准」。
 *    缺点：完全奖励"少报"——一个只在 1 条上开口、说对了的系统能拿满分。
 *
 * 2. **四分类口径（with-unmentioned）**
 *    把 UNMENTIONED 当成第四个类别，全量对比。
 *    回答的问题：「系统的方面判定整体有多准」。
 *    缺点：UNMENTIONED 占绝对多数（如台词 96%），全猜未提及就有 96% 准确率。
 *
 * **两个口径必须并列报告**，只报一个都会误导。这也是决策记录 §9.8
 * 「不能只报 micro-average」的同一个道理：单一数字一定可以被挑刺。
 *
 * ## 另一个必须算的数字：隐式方面漏检率
 *
 * 标注集里 `implicit_aspects` 记录了「作者确实评价了该维度、但锚点词没出现」。
 * 规则引擎在构造上抓不到这些，这个比例就是它召回率的天花板。
 */
@Slf4j
@Service
public class AspectEvaluationService {

    /** 标注列 → 中文方面名。CSV 用英文列名，评测输出用中文，与界面一致。 */
    private static final Map<String, String> COL2CN = new LinkedHashMap<>() {{
        put("plot", "剧情");
        put("acting", "演技");
        put("visual", "画面特效");
        put("music", "配乐音效");
        put("pace", "节奏");
        put("dialogue", "台词");
    }};

    private final AnalyzerRegistry analyzerRegistry;

    public AspectEvaluationService(AnalyzerRegistry analyzerRegistry) {
        this.analyzerRegistry = analyzerRegistry;
    }

    /**
     * 在标注集上评测指定模型。
     *
     * @param modelKey   模型标识（L0/L2/L1）
     * @param annotationPath 标注集路径
     * @param limit      样本上限（0=全部）
     */
    public Map<String, Object> evaluate(String modelKey, Path annotationPath, int limit)
            throws IOException {
        List<AnnotatedSample> samples = loadAnnotations(annotationPath);
        if (limit > 0 && limit < samples.size()) {
            samples = samples.subList(0, limit);
        }
        if (samples.isEmpty()) {
            throw new IllegalStateException("标注集为空或全部被 quality 过滤：" + annotationPath);
        }

        SentimentAnalyzer analyzer = analyzerRegistry.resolve(modelKey);
        // 方面分析复用同一模型做子句级分类，保证「文档级用的模型」与「方面级用的模型」一致
        AspectAnalyzer aspectAnalyzer = analyzerRegistry.aspectAnalyzer(modelKey);

        Map<String, AspectStats> strict = new LinkedHashMap<>();
        Map<String, AspectStats> withUnmentioned = new LinkedHashMap<>();
        for (String cn : COL2CN.values()) {
            strict.put(cn, new AspectStats());
            withUnmentioned.put(cn, new AspectStats());
        }

        // 隐式方面的统计
        int implicitTotal = 0;           // 标注里「隐含提及」的方面实例总数
        int implicitMissed = 0;          // 系统没抓到的
        Map<String, int[]> implicitPerAspect = new LinkedHashMap<>();
        for (String cn : COL2CN.values()) {
            implicitPerAspect.put(cn, new int[]{0, 0});   // [总数, 漏检]
        }

        long start = System.currentTimeMillis();
        for (AnnotatedSample s : samples) {
            Map<String, AspectResult> predicted = aspectAnalyzer.analyze(s.text());
            for (Map.Entry<String, String> e : COL2CN.entrySet()) {
                String col = e.getKey();
                String cn = e.getValue();
                String goldRaw = s.labels().get(col);
                if (goldRaw == null) {
                    continue;
                }
                SentimentPolarity gold = parse(goldRaw);
                AspectResult pred = predicted.get(cn);
                boolean predMentioned = pred != null && pred.mentioned();
                SentimentPolarity predPol = predMentioned ? pred.polarity() : SentimentPolarity.NEUTRAL;

                // 四分类口径：UNMENTIONED 当作独立类别，全量对比
                String goldClass = isUnmentioned(goldRaw) ? "UNMENTIONED" : gold.name();
                String predClass = predMentioned ? predPol.name() : "UNMENTIONED";
                withUnmentioned.get(cn).record(goldClass, predClass);

                // strict 口径：只在双方都认为提及时比较极性
                if (!isUnmentioned(goldRaw) && predMentioned) {
                    strict.get(cn).record(gold.name(), predPol.name());
                }

                // 隐式方面：标注说是隐含的，系统抓到了吗
                if (s.implicit().contains(col)) {
                    implicitTotal++;
                    implicitPerAspect.get(cn)[0]++;
                    if (!predMentioned) {
                        implicitMissed++;
                        implicitPerAspect.get(cn)[1]++;
                    }
                }
            }
        }
        long elapsed = System.currentTimeMillis() - start;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("model", analyzer.name());
        out.put("sampleCount", samples.size());
        out.put("elapsedMs", elapsed);
        out.put("strict", buildAspectTable(strict));
        out.put("withUnmentioned", buildAspectTable(withUnmentioned));

        // 隐式方面漏检
        // 检出行为诊断：系统到底"开口"多少、开对了多少
        Map<String, Object> behavior = new LinkedHashMap<>();
        int goldMentionedTotal = 0;
        int predMentionedTotal = 0;
        int bothMentioned = 0;
        for (AnnotatedSample s : samples) {
            Map<String, AspectResult> predicted = aspectAnalyzer.analyze(s.text());
            for (Map.Entry<String, String> e : COL2CN.entrySet()) {
                String gold = s.labels().get(e.getKey());
                boolean goldM = gold != null && !isUnmentioned(gold);
                AspectResult pr = predicted.get(e.getValue());
                boolean predM = pr != null && pr.mentioned();
                if (goldM) goldMentionedTotal++;
                if (predM) predMentionedTotal++;
                if (goldM && predM) bothMentioned++;
            }
        }
        behavior.put("goldMentionedInstances", goldMentionedTotal);
        behavior.put("predMentionedInstances", predMentionedTotal);
        behavior.put("bothMentioned", bothMentioned);
        // 系统的开口率 / 标注的开口率 —— 两者差得远说明召回被严重牺牲
        behavior.put("predMentionRate", round4((double) predMentionedTotal
                / Math.max(1, samples.size() * COL2CN.size())));
        behavior.put("goldMentionRate", round4((double) goldMentionedTotal
                / Math.max(1, samples.size() * COL2CN.size())));
        behavior.put("mentionRecall", goldMentionedTotal == 0 ? null
                : round4((double) bothMentioned / goldMentionedTotal));
        behavior.put("note", "mentionRecall = 系统抓到的提及 / 标注里的全部提及。"
                + "规则锚定的典型形态是开口率远低于标注，这正是隐式方面漏检的直接体现。");
        out.put("mentionBehavior", behavior);

        Map<String, Object> implicit = new LinkedHashMap<>();
        implicit.put("total", implicitTotal);
        implicit.put("missed", implicitMissed);
        implicit.put("detectionRate", implicitTotal == 0 ? null
                : round4(1.0 - (double) implicitMissed / implicitTotal));
        List<Map<String, Object>> perAspect = new ArrayList<>();
        for (Map.Entry<String, int[]> e : implicitPerAspect.entrySet()) {
            int total = e.getValue()[0];
            if (total == 0) {
                continue;
            }
            int missed = e.getValue()[1];
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("aspect", e.getKey());
            row.put("implicitCount", total);
            row.put("missed", missed);
            row.put("detectionRate", round4(1.0 - (double) missed / total));
            perAspect.add(row);
        }
        implicit.put("perAspect", perAspect);
        out.put("implicit", implicit);
        out.put("caveat", caveatNote());
        return out;
    }

    private boolean isUnmentioned(String raw) {
        return "UNMENTIONED".equalsIgnoreCase(raw) || raw.isBlank();
    }

    private String caveatNote() {
        return "两种口径必须并列报告：strict 只看双方都提及的样本（奖励少报），"
                + "withUnmentioned 把未提及当第四类（未提及占多数时准确率虚高）。"
                + "隐式方面检测率衡量的是「规则锚定在构造上抓不到的表达」比例。";
    }

    /** 低于这个样本量的指标不可信，报告里要显式标注。 */
    private static final int MIN_RELIABLE_N = 20;

    private List<Map<String, Object>> buildAspectTable(Map<String, AspectStats> stats) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map.Entry<String, AspectStats> e : stats.entrySet()) {
            AspectStats st = e.getValue();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("aspect", e.getKey());
            row.put("n", st.total);
            row.put("accuracy", st.total == 0 ? null : round4((double) st.correct / st.total));
            row.put("precision", st.total == 0 ? null : round4(st.macroPrecision()));
            row.put("recall", st.total == 0 ? null : round4(st.macroRecall()));
            row.put("f1", st.total == 0 ? null : round4(st.macroF1()));
            // 样本量告警：实测 strict 口径下「台词」只有 2 条、「节奏」9 条，
            // 这种 n 算出来的 F1 波动极大，不能当结论报。宁可标出来让人别引用。
            row.put("reliable", st.total >= MIN_RELIABLE_N);
            row.put("note", st.total == 0 ? "该方面在标注集中无样本"
                    : (st.total < MIN_RELIABLE_N
                    ? "样本量 " + st.total + " < " + MIN_RELIABLE_N + "，指标不可靠，仅供参照"
                    : null));
            rows.add(row);
        }
        return rows;
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }

    private SentimentPolarity parse(String raw) {
        if (raw == null) return SentimentPolarity.NEUTRAL;
        return switch (raw.trim().toUpperCase()) {
            case "POSITIVE" -> SentimentPolarity.POSITIVE;
            case "NEGATIVE" -> SentimentPolarity.NEGATIVE;
            default -> SentimentPolarity.NEUTRAL;
        };
    }

    /**
     * 读标注集。只接受 quality=ok 的行 —— 低参考价值样本必须排除。
     *
     * 注意 reviewed 也要为 true：未复核的草稿不能当金标准。
     * 这是「AI 标注 ≠ 人工标注」的代码级落实。
     */
    private List<AnnotatedSample> loadAnnotations(Path path) throws IOException {
        if (!Files.exists(path)) {
            throw new IllegalStateException("标注集不存在：" + path.toAbsolutePath());
        }
        List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
        List<AnnotatedSample> out = new ArrayList<>();
        int skippedQuality = 0;
        int skippedReviewed = 0;

        boolean first = true;
        List<String> cols = new ArrayList<>();
        for (String line : lines) {
            if (line.isBlank()) continue;
            String[] f = TestSetLoader.parseCsvLine(line);
            if (first) {
                first = false;
                for (String c : f) cols.add(c.trim());
                continue;
            }
            Map<String, String> row = new LinkedHashMap<>();
            for (int i = 0; i < cols.size(); i++) {
                row.put(cols.get(i), i < f.length ? f[i].trim() : "");
            }
            String quality = row.getOrDefault("quality", "");
            if (!"ok".equalsIgnoreCase(quality)) {
                skippedQuality++;
                continue;
            }
            if (!"true".equalsIgnoreCase(row.getOrDefault("reviewed", ""))) {
                skippedReviewed++;
                continue;
            }
            String text = row.get("text");
            if (text == null || text.isBlank()) continue;

            Map<String, String> labels = new LinkedHashMap<>();
            for (String col : COL2CN.keySet()) {
                labels.put(col, row.getOrDefault(col, "UNMENTIONED"));
            }
            java.util.Set<String> implicit = new java.util.LinkedHashSet<>();
            for (String k : row.getOrDefault("implicit_aspects", "").split(",")) {
                if (!k.isBlank()) implicit.add(k.trim());
            }
            out.add(new AnnotatedSample(row.get("id"), text, labels, implicit));
        }
        log.info("加载标注集：{} 条可用（跳过 quality!=ok {} 条、未复核 {} 条）",
                out.size(), skippedQuality, skippedReviewed);
        return out;
    }

    private record AnnotatedSample(String id, String text,
                                   Map<String, String> labels,
                                   java.util.Set<String> implicit) {}

    /** 单个方面的混淆计数（支持四类：正/中/负/未提及）。 */
    private static class AspectStats {
        int total;
        int correct;
        final Map<String, Integer> tp = new LinkedHashMap<>();
        final Map<String, Integer> fp = new LinkedHashMap<>();
        final Map<String, Integer> fn = new LinkedHashMap<>();

        void record(String actual, String predicted) {
            total++;
            if (actual.equals(predicted)) {
                correct++;
                tp.merge(actual, 1, Integer::sum);
            } else {
                fp.merge(predicted, 1, Integer::sum);
                fn.merge(actual, 1, Integer::sum);
            }
        }

        private double f1Of(String label) {
            int t = tp.getOrDefault(label, 0);
            int f1 = fp.getOrDefault(label, 0);
            int f2 = fn.getOrDefault(label, 0);
            if (t + f1 + f2 == 0) return Double.NaN;
            double p = (t + f1 == 0) ? 0 : (double) t / (t + f1);
            double r = (t + f2 == 0) ? 0 : (double) t / (t + f2);
            return (p + r == 0) ? 0 : 2 * p * r / (p + r);
        }

        double macroF1() {
            double sum = 0;
            int n = 0;
            for (String label : new String[]{"POSITIVE", "NEUTRAL", "NEGATIVE", "UNMENTIONED"}) {
                double v = f1Of(label);
                if (!Double.isNaN(v)) {
                    sum += v;
                    n++;
                }
            }
            return n == 0 ? 0 : sum / n;
        }

        double macroPrecision() {
            double sum = 0;
            int n = 0;
            for (String label : new String[]{"POSITIVE", "NEUTRAL", "NEGATIVE", "UNMENTIONED"}) {
                int t = tp.getOrDefault(label, 0);
                int f1 = fp.getOrDefault(label, 0);
                int f2 = fn.getOrDefault(label, 0);
                if (t + f1 + f2 == 0) continue;
                sum += (t + f1 == 0) ? 0 : (double) t / (t + f1);
                n++;
            }
            return n == 0 ? 0 : sum / n;
        }

        double macroRecall() {
            double sum = 0;
            int n = 0;
            for (String label : new String[]{"POSITIVE", "NEUTRAL", "NEGATIVE", "UNMENTIONED"}) {
                int t = tp.getOrDefault(label, 0);
                int f1 = fp.getOrDefault(label, 0);
                int f2 = fn.getOrDefault(label, 0);
                if (t + f1 + f2 == 0) continue;
                sum += (t + f2 == 0) ? 0 : (double) t / (t + f2);
                n++;
            }
            return n == 0 ? 0 : sum / n;
        }
    }
}
