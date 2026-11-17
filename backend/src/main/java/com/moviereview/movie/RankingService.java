package com.moviereview.movie;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 全库榜单。
 *
 * <p><b>只做数据支持的榜</b>：维度榜（某维最好/最差）与结构榜（维度分化度、
 * 样本完备度）。不做「热榜」「最受欢迎」「活跃度」——数据里 author 只有 2 个、
 * like_count 全为 0、created_at 只有 5 个导入日期，那些榜做出来全是假的。
 *
 * <p><b>所有维度榜只收录样本达标的影片</b>。否则会出现「2 条评论打出 90 分、
 * 全库第一」这种荒谬结论（AGENTS.md 里「样本量 < 20 不可引用」的同一个原则）。
 */
@Service
@RequiredArgsConstructor
public class RankingService {

    private final AnalysisService analysisService;

    /** 每个榜的条数。 */
    private static final int TOP_N = 8;

    public Map<String, Object> rankings() {
        Map<String, Object> matrix = analysisService.aspectMatrix();

        @SuppressWarnings("unchecked")
        List<String> dims = (List<String>) matrix.get("aspects");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> movies = (List<Map<String, Object>>) matrix.get("movies");
        @SuppressWarnings("unchecked")
        Map<String, List<Map<String, Object>>> aspectRanks =
                (Map<String, List<Map<String, Object>>>) matrix.get("aspectRanks");

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("aspects", dims);

        // ========== 1. 各维度榜（只取样本达标的） ==========
        Map<String, Object> byAspect = new LinkedHashMap<>();
        for (String d : dims) {
            List<Map<String, Object>> ranked = aspectRanks == null || aspectRanks.get(d) == null
                    ? List.of() : aspectRanks.get(d);

            List<Map<String, Object>> best = ranked.stream()
                    .filter(r -> Boolean.TRUE.equals(r.get("sufficientData")))
                    .limit(TOP_N)
                    .toList();

            // 最差榜也只要达标的 —— 样本不足的"低分"只是平滑把分数拉向 50 的副作用
            List<Map<String, Object>> worst = new ArrayList<>(ranked.stream()
                    .filter(r -> Boolean.TRUE.equals(r.get("sufficientData")))
                    .toList());
            worst.sort((a, b) -> Double.compare(
                    num(a.get("smoothedScore")), num(b.get("smoothedScore"))));

            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("dimension", d);
            entry.put("best", best);
            entry.put("worst", worst.stream().limit(3).toList());
            // 该维度有多少部片样本达标 —— 榜本身可不可信全看这个数
            entry.put("sufficientCount", ranked.stream()
                    .filter(r -> Boolean.TRUE.equals(r.get("sufficientData"))).count());
            entry.put("totalCount", ranked.size());
            byAspect.put(d, entry);
        }
        out.put("byAspect", byAspect);

        // ========== 2. 结构榜：维度分化度 ==========
        // 每部片五维的极差（max-min）。极差大 = 有鲜明倾向，小 = 各维平均。
        // 这个指标不依赖任何单一维度的样本量，是对"片子有没有特点"的度量。
        List<Map<String, Object>> spreads = new ArrayList<>();
        // ========== 3. 结构榜：样本完备度 ==========
        List<Map<String, Object>> coverage = new ArrayList<>();

        for (Map<String, Object> m : movies) {
            @SuppressWarnings("unchecked")
            Map<String, Map<String, Object>> asp = (Map<String, Map<String, Object>>) m.get("aspects");
            if (asp == null) {
                continue;
            }

            double max = -1;
            double min = 101;
            int ok = 0;
            int totalMentions = 0;
            for (String d : dims) {
                Map<String, Object> c = asp.get(d);
                if (c == null) {
                    continue;
                }
                int n = numInt(c.get("sampleCount"));
                totalMentions += n;
                if (Boolean.TRUE.equals(c.get("sufficientData"))) {
                    ok++;
                }
                if (n > 0) {
                    double s = num(c.get("smoothedScore"));
                    max = Math.max(max, s);
                    min = Math.min(min, s);
                }
            }

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", m.get("id"));
            row.put("title", m.get("title"));
            row.put("positiveRate", m.get("positiveRate"));
            row.put("sufficientDims", ok);
            row.put("totalDims", dims.size());
            row.put("mentions", totalMentions);
            row.put("spread", max < 0 ? 0.0 : Math.round((max - min) * 10) / 10.0);
            spreads.add(row);
            coverage.add(row);
        }

        spreads.sort((a, b) -> Double.compare(num(b.get("spread")), num(a.get("spread"))));
        out.put("mostDistinct", spreads.subList(0, Math.min(TOP_N, spreads.size())));
        out.put("mostFlat", reverse(spreads).subList(0, Math.min(TOP_N, spreads.size())));

        coverage.sort((a, b) -> {
            int c = Integer.compare(numInt(b.get("sufficientDims")), numInt(a.get("sufficientDims")));
            return c != 0 ? c : Integer.compare(numInt(b.get("mentions")), numInt(a.get("mentions")));
        });
        out.put("wellCovered", coverage.subList(0, Math.min(TOP_N, coverage.size())));
        out.put("poorlyCovered", reverse(coverage).subList(0, Math.min(TOP_N, coverage.size())));

        out.put("note", "所有维度榜只收录样本达标的影片（≥"
                + com.moviereview.aspect.AspectAggregate.SUFFICIENT_THRESHOLD
                + " 条提及）。不做热度榜：数据里作者只有 2 个、点赞全为 0，"
                + "任何「最热门」「最活跃」的排行都会是假数据。");
        return out;
    }

    private <T> List<T> reverse(List<T> in) {
        List<T> out = new ArrayList<>(in);
        java.util.Collections.reverse(out);
        return out;
    }

    private double num(Object v) {
        return v instanceof Number n ? n.doubleValue() : 0.0;
    }

    private int numInt(Object v) {
        return v instanceof Number n ? n.intValue() : 0;
    }
}
