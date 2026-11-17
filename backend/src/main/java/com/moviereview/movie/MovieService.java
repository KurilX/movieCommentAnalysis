package com.moviereview.movie;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 电影服务。
 *
 * 好评率来自真实星级（rating >= 4 的占比），这是数据集里唯一的真实标签。
 */
@Service
@RequiredArgsConstructor
public class MovieService {

    private final MovieMapper movieMapper;
    private final CommentMapper commentMapper;

    /**
     * 「未分类评论」占位影片的 id。
     *
     * 它是 CommentController 给「提交时没指定电影」的评论准备的回收站，
     * 不是一部真实影片。列表与矩阵都必须排除它 —— 否则首页会多出一行
     * 「未分类评论 / 好评率 0%」，既污染排序也会拖低全库统计。
     */
    public static final String UNCLASSIFIED_ID = "M_unclassified";

    /**
     * 电影列表（含好评率）。
     *
     * @param sort 排序：positiveRate / commentCount / title
     * @param q    搜索关键词（按片名过滤）
     */
    public List<Map<String, Object>> list(String sort, String q) {
        LambdaQueryWrapper<Movie> wrapper = new LambdaQueryWrapper<>();
        wrapper.ne(Movie::getId, UNCLASSIFIED_ID);
        if (q != null && !q.isBlank()) {
            wrapper.like(Movie::getTitle, q.trim());
        }
        List<Movie> movies = movieMapper.selectList(wrapper);

        // ⚠️ 一次性取出所有电影的好评统计，而不是在循环里逐部查。
        //
        // 原实现：每部电影调一次 positiveRate()，而它会 selectList 把该片**全部评论**
        // 加载进内存再 stream 统计 —— 20 部 × 200 条 = 4000 行全量加载，只为算 20 个百分比。
        // 实测首页接口 236ms，其中绝大部分是这个 N+1 的 IO 与对象构造开销。
        //
        // 现在：一条 GROUP BY 查询返回 20 行聚合结果，循环里只做内存查表。
        Map<String, CommentMapper.RatingStat> stats = new java.util.HashMap<>();
        for (CommentMapper.RatingStat s : commentMapper.ratingStats()) {
            stats.put(s.getMovieId(), s);
        }

        List<Map<String, Object>> result = new ArrayList<>();
        for (Movie m : movies) {
            result.add(toListItem(m, stats.get(m.getId())));
        }

        String sortKey = (sort == null || sort.isBlank()) ? "positiveRate" : sort;
        switch (sortKey) {
            case "commentCount" -> result.sort(
                    Comparator.comparingInt((Map<String, Object> r) -> (int) r.get("commentCount")).reversed());
            case "title" -> result.sort(
                    Comparator.comparing(r -> (String) r.get("title")));
            default -> result.sort(
                    Comparator.comparingDouble((Map<String, Object> r) -> (double) r.get("positiveRate")).reversed());
        }
        return result;
    }

    /**
     * 从聚合统计行算出好评率；无数据时返回 0。
     *
     * 不设 private：AnalysisService 的首页矩阵要用同一口径算好评率，
     * 各写一份迟早会漂移成两个数。
     */
    static double positiveRateOf(CommentMapper.RatingStat stat) {
        if (stat == null || stat.getTotal() == null || stat.getTotal() == 0) {
            return 0.0;
        }
        long positive = stat.getPositive() == null ? 0 : stat.getPositive();
        return (double) positive / stat.getTotal();
    }

    private Map<String, Object> toListItem(Movie m, CommentMapper.RatingStat stat) {
        Map<String, Object> item = new java.util.LinkedHashMap<>();
        item.put("id", m.getId());
        item.put("title", m.getTitle());
        item.put("year", m.getReleaseYear());
        item.put("director", m.getDirector());
        item.put("posterUrl", m.getPosterUrl());
        item.put("commentCount", m.getCommentCount() == null ? 0 : m.getCommentCount());
        item.put("positiveRate", positiveRateOf(stat));
        return item;
    }

    /**
     * 好评率 = rating >= 4 的评论占比（真实星级，非模型预测）。
     *
     * 单部查询用；列表页请勿在循环里调这个（那就是 N+1）。
     */
    public double positiveRate(String movieId) {
        return positiveRateOf(commentMapper.ratingStatOf(movieId));
    }

    /**
     * 情感分布（来自预计算的分析结果）。
     */
    public Map<String, Integer> sentimentDistribution(String movieId) {
        Map<String, Integer> dist = new java.util.LinkedHashMap<>();
        dist.put("positive", 0);
        dist.put("neutral", 0);
        dist.put("negative", 0);

        // 一条 SQL 聚合算完三类计数，不再把该片全部评论加载进内存。
        // 口径与改动前一致：4-5 星=正面、3 星=中性、1-2 星=负面、rating 为空算中性。
        List<Map<String, Object>> rows = commentMapper.sentimentDistributionOf(movieId);
        if (rows.isEmpty()) {
            return dist;
        }
        // ⚠️ 不能直接按小写 key 取：H2（测试库）会把未加引号的别名折叠成大写 POSITIVE，
        // 而 MySQL 保留原样。所以这里做大小写不敏感查找，两个库都能跑。
        Map<String, Object> r = normalizeKeys(rows.get(0));
        dist.put("positive", toInt(r.get("positive")));
        dist.put("neutral", toInt(r.get("neutral")));
        dist.put("negative", toInt(r.get("negative")));
        return dist;
    }

    /** 把结果行的 key 统一转小写，消除 H2 / MySQL 的大小写差异。 */
    private static Map<String, Object> normalizeKeys(Map<String, Object> row) {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, Object> e : row.entrySet()) {
            out.put(e.getKey() == null ? null : e.getKey().toLowerCase(java.util.Locale.ROOT),
                    e.getValue());
        }
        return out;
    }

    /**
     * 从聚合结果里取数值。
     *
     * 不能假定只有 `Number` —— H2 在 MySQL 兼容模式下 `SUM()` 可能返回
     * BigDecimal/Long 之外的形态，某些驱动还会给字符串。历史上这里只用
     * `((Number) v).intValue()` 会在测试库上直接抛类型转换错误（被外面吞成 0）。
     */
    private static int toInt(Object v) {
        if (v == null) {
            return 0;
        }
        if (v instanceof Number n) {
            return n.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** 从真实星级推导极性（无分析结果时的回退）。 */
    private String polarityOf(CommentEntity c) {
        if (c.getRating() == null) return "NEUTRAL";
        if (c.getRating() >= 4) return "POSITIVE";
        if (c.getRating() == 3) return "NEUTRAL";
        return "NEGATIVE";
    }

    public List<CommentEntity> commentsOf(String movieId) {
        return commentMapper.selectList(
                new LambdaQueryWrapper<CommentEntity>().eq(CommentEntity::getMovieId, movieId));
    }

    public Movie findById(String id) {
        return movieMapper.selectById(id);
    }

    public long countMovies() {
        return movieMapper.selectCount(null);
    }

    public long countComments() {
        return commentMapper.selectCount(null);
    }
}
