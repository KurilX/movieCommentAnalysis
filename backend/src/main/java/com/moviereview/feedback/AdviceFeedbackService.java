package com.moviereview.feedback;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.moviereview.movie.AnalysisService;
import com.moviereview.movie.MovieService;
import com.moviereview.movie.ViewingAdviceService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 观影建议反馈服务。
 *
 * <p><b>这不是社区互动，是线上评测</b>。系统给出「值得一看 / 褒贬不一」，
 * 用户投"准"或"不准"，据此算「系统结论 vs 用户判断」的一致率。
 * 这是唯一能验证推荐质量的线上信号 —— 离线指标（Acc / macro-F1）
 * 衡量的是文档级情感分类，不是"这个建议对不对"。
 *
 * <p><b>为什么不做"基于反馈的推荐"</b>：数据里 author 只有 2 个，
 * 任何用户行为驱动的推荐都会退化成"基于 1 个人的偏好"，
 * 那在答辩现场是硬伤。这里只做收集与统计。
 */
@Service
@RequiredArgsConstructor
public class AdviceFeedbackService {

    private final AdviceFeedbackMapper mapper;
    private final MovieService movieService;
    private final AnalysisService analysisService;
    private final ViewingAdviceService viewingAdviceService;

    /**
     * 投票（幂等：已投过则改判）。
     *
     * @param agrees true = 认为系统判断准
     */
    public Map<String, Object> vote(Long userId, String movieId, boolean agrees) {
        if (movieService.findById(movieId) == null) {
            throw new IllegalArgumentException("电影不存在");
        }

        // 快照当前结论：以后重跑分析结论变了，这条历史投票仍可对应
        String verdict = currentVerdict(movieId);

        AdviceFeedback existing = mapper.selectOne(
                new LambdaQueryWrapper<AdviceFeedback>()
                        .eq(AdviceFeedback::getUserId, userId)
                        .eq(AdviceFeedback::getMovieId, movieId));

        if (existing == null) {
            AdviceFeedback f = new AdviceFeedback();
            f.setUserId(userId);
            f.setMovieId(movieId);
            f.setAgrees(agrees);
            f.setSystemVerdict(verdict);
            f.setCreatedAt(LocalDateTime.now());
            f.setUpdatedAt(LocalDateTime.now());
            mapper.insert(f);
        } else {
            // 改判：更新 agrees 与结论快照。
            // createdAt 保持不动 —— 它是「第一次表态」的时间，改判不该覆盖它。
            existing.setAgrees(agrees);
            existing.setSystemVerdict(verdict);
            existing.setUpdatedAt(LocalDateTime.now());
            mapper.updateById(existing);
        }
        return stats(movieId);
    }

    /** 取消投票。 */
    public Map<String, Object> retract(Long userId, String movieId) {
        mapper.delete(new LambdaQueryWrapper<AdviceFeedback>()
                .eq(AdviceFeedback::getUserId, userId)
                .eq(AdviceFeedback::getMovieId, movieId));
        return stats(movieId);
    }

    /** 当前用户对某片的投票（未投过返回 null）。 */
    public Boolean myVote(Long userId, String movieId) {
        if (userId == null) {
            return null;
        }
        AdviceFeedback f = mapper.selectOne(new LambdaQueryWrapper<AdviceFeedback>()
                .eq(AdviceFeedback::getUserId, userId)
                .eq(AdviceFeedback::getMovieId, movieId));
        return f == null ? null : f.getAgrees();
    }

    /** 单片反馈统计。 */
    public Map<String, Object> stats(String movieId) {
        List<AdviceFeedback> all = mapper.selectList(
                new LambdaQueryWrapper<AdviceFeedback>()
                        .eq(AdviceFeedback::getMovieId, movieId));

        int agree = 0;
        int disagree = 0;
        for (AdviceFeedback f : all) {
            if (Boolean.TRUE.equals(f.getAgrees())) {
                agree++;
            } else {
                disagree++;
            }
        }
        int total = agree + disagree;

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("movieId", movieId);
        m.put("agreeCount", agree);
        m.put("disagreeCount", disagree);
        m.put("totalVotes", total);
        // 样本不足时不给百分比 —— 1 票 100% 一致率毫无意义，
        // 与「n<20 不可引用」是同一条原则。
        m.put("agreementRate", total == 0 ? null : round3((double) agree / total));
        m.put("reliable", total >= 5);
        m.put("note", total == 0
                ? "还没有用户对这条建议表态"
                : total < 5
                ? "只有 " + total + " 票，一致率波动极大，仅供参考"
                : "共 " + total + " 票");
        return m;
    }

    /**
     * 全库一致率总览（线上评测的核心数字）。
     *
     * 按「系统当时给的结论」分组统计 —— 光看总体一致率会掩盖
     * 「系统说推荐时更准、说不推荐时更不准」这类结构性偏差。
     */
    public Map<String, Object> overview() {
        List<AdviceFeedback> all = mapper.selectList(null);

        Map<String, int[]> byVerdict = new LinkedHashMap<>();   // verdict -> [agree, disagree]
        Map<String, int[]> byMovie = new LinkedHashMap<>();     // movieId -> [agree, disagree]
        int agree = 0;
        int disagree = 0;

        for (AdviceFeedback f : all) {
            boolean a = Boolean.TRUE.equals(f.getAgrees());
            if (a) {
                agree++;
            } else {
                disagree++;
            }
            String v = f.getSystemVerdict() == null ? "UNKNOWN" : f.getSystemVerdict();
            byVerdict.computeIfAbsent(v, k -> new int[2])[a ? 0 : 1]++;
            byMovie.computeIfAbsent(f.getMovieId(), k -> new int[2])[a ? 0 : 1]++;
        }

        int total = agree + disagree;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totalVotes", total);
        out.put("agreeCount", agree);
        out.put("disagreeCount", disagree);
        out.put("agreementRate", total == 0 ? null : round3((double) agree / total));
        out.put("reliable", total >= 5);

        List<Map<String, Object>> verdictRows = new ArrayList<>();
        for (Map.Entry<String, int[]> e : byVerdict.entrySet()) {
            int[] c = e.getValue();
            int t = c[0] + c[1];
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("verdict", e.getKey());
            row.put("agree", c[0]);
            row.put("disagree", c[1]);
            row.put("total", t);
            row.put("agreementRate", t == 0 ? null : round3((double) c[0] / t));
            verdictRows.add(row);
        }
        out.put("byVerdict", verdictRows);

        // 分影片：找出「用户最不认同」的几部，这是最有价值的信号 ——
        // 它直接指出系统的结论在哪里系统性地偏了。
        List<Map<String, Object>> movieRows = new ArrayList<>();
        for (Map.Entry<String, int[]> e : byMovie.entrySet()) {
            int[] c = e.getValue();
            int t = c[0] + c[1];
            var movie = movieService.findById(e.getKey());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("movieId", e.getKey());
            row.put("title", movie == null ? null : movie.getTitle());
            row.put("agree", c[0]);
            row.put("disagree", c[1]);
            row.put("total", t);
            row.put("agreementRate", t == 0 ? null : round3((double) c[0] / t));
            movieRows.add(row);
        }
        movieRows.sort((a, b) -> {
            // 先按不同意数降序（问题最多的排前面），再按总票数
            int c = Integer.compare((int) b.get("disagree"), (int) a.get("disagree"));
            return c != 0 ? c : Integer.compare((int) b.get("total"), (int) a.get("total"));
        });
        out.put("byMovie", movieRows);

        out.put("note", total == 0
                ? "还没有任何反馈。在影片详情页对观影建议投「准 / 不准」后，这里会算出"
                  + "「系统结论 vs 用户判断」的一致率 —— 这是离线指标测不到的东西。"
                : total < 5
                ? "总票数仅 " + total + "，一致率波动极大，不可作为结论引用。"
                  + "建议至少收集 30 票再看趋势。"
                : "共 " + total + " 票。注意：投票者只有系统内的注册用户，"
                  + "存在自选择偏差，一致率不能等同于「推荐准确率」。");
        return out;
    }

    /** 取当前系统对某片给出的结论（用于投票快照）。 */
    private String currentVerdict(String movieId) {
        try {
            Map<String, Object> advice = viewingAdviceService.advice(
                    movieService.sentimentDistribution(movieId),
                    analysisService.movieAspects(movieId));
            Object v = advice.get("verdict");
            return v == null ? "UNKNOWN" : String.valueOf(v);
        } catch (Exception e) {
            // 结论算不出来不影响投票本身，标 UNKNOWN 即可
            return "UNKNOWN";
        }
    }

    private double round3(double v) {
        return Math.round(v * 1000) / 1000.0;
    }
}
