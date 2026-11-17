package com.moviereview.movie;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.moviereview.aspect.AspectAnalyzer;
import com.moviereview.aspect.AspectResult;
import com.moviereview.keyword.Keyword;
import com.moviereview.keyword.TfIdfKeywordExtractor;
import com.moviereview.sentiment.AnalysisResult;
import com.moviereview.sentiment.AnalyzerRegistry;
import com.moviereview.sentiment.SentimentAnalyzer;
import com.moviereview.sentiment.SentimentPolarity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;

/**
 * 分析服务：预计算 + 电影级聚合。
 *
 * 详情页读预计算结果（秒开），提交评论走实时分析。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AnalysisService {

    private final CommentMapper commentMapper;
    private final CommentAnalysisMapper analysisMapper;
    private final CommentAspectMapper aspectMapper;
    private final MovieMapper movieMapper;
    private final ObjectMapper objectMapper;

    /**
     * 分析器注册表 —— 全系统唯一的模型装配点。
     *
     * 在此之前这里是 {@code new L0RuleSentimentAnalyzer()}，
     * 于是"多模型"只存在于界面上：前端有 L2/L1 按钮，后端永远跑 L0。
     */
    private final AnalyzerRegistry analyzerRegistry;

    private final TfIdfKeywordExtractor keywordExtractor = new TfIdfKeywordExtractor();

    /**
     * 雷达图展示的维度。
     *
     * **判据已从「全库覆盖率 ≥ 5%」改为「多少部影片能达到足够样本」**，因为雷达图是
     * 每部电影一张，全库平均覆盖率不能代表单部影片的可读性。
     *
     * 实测（4000 条 / 20 部，2026-11-11，AspectPerMovieStats）：
     *
     * | 维度     | 全库覆盖 | 每部中位样本 | 达 10 部的影片 |
     * |---------|---------|------------|--------------|
     * | 剧情     | 12.95%  | 27         | 19/20        |
     * | 演技     |  7.98%  |  9         |  9/20        |
     * | 画面特效  |  5.20%  |  7         |  4/20        |
     * | 配乐音效  |  5.43%  |  8         |  8/20        |
     * | 节奏     |  3.63%  |  5         |  7/20        |
     * | 台词     |  1.33%  |  2         |  1/20        |
     *
     * 结论：
     * - **节奏纳入展示**。虽然全库覆盖率 3.63% 未过 5%，但"达 10 部的影片"有 7 部，
     *   比已在展示的「画面特效」（4 部）更好。用覆盖率一刀切会误杀它。
     * - **台词仍不展示**。中位样本 2 条、只有 1 部影片达标，雷达图上基本是噪声。
     *
     * 另外两种处理都不诚实，故未采用：
     * - 把阈值从 5% 改成 3% 来"让数据合格"——那是改标准迁就结果；
     * - 强行补词凑到 5%——实测宽口径上限能到 11% 但误报极多，精度换覆盖率不划算。
     */
    private static final List<String> DISPLAYED_ASPECTS =
            List.of("剧情", "演技", "画面特效", "配乐音效", "节奏");

    public List<String> displayedAspects() {
        return DISPLAYED_ASPECTS;
    }

    // ========== 预计算 ==========

    /** 批量写入的单批行数上限。 */
    private static final int BATCH_SIZE = 500;

    /** 方面维度数（纵表一条评论最多产生这么多行）。 */
    private static final int ASPECT_COUNT = 6;

    /**
     * 重跑全库分析（幂等：覆盖而非新增）。
     *
     * 性能：4000 条评论 × (1 analysis + 6 aspect) ≈ 28000 行。
     * 逐条 insert 会产生 28000 次 SQL 往返（实测约 3 分钟），
     * 这里改为「多行 VALUES 批量插入 + 每 BATCH_SIZE 行冲刷一次」。
     *
     * 事务：整体单事务（首行即全表清空，必须保证「要么全旧要么全新」）。
     *
     * @return 分析的评论条数
     */
    @org.springframework.transaction.annotation.Transactional
    public int rerunAll() {
        analysisMapper.delete(null);
        aspectMapper.delete(null);

        // 重跑与实时提交共用同一套选路，避免两条路径用不同模型、口径分裂
        String modelKey = analyzerRegistry.defaultKey();
        SentimentAnalyzer analyzer = analyzerRegistry.resolve(modelKey);
        AspectAnalyzer aspectAnalyzer = analyzerRegistry.aspectAnalyzer(modelKey);
        log.info("全库重跑使用模型：{}", analyzer.name());

        List<CommentEntity> comments = commentMapper.selectList(null);

        List<CommentAnalysis> analysisBuf = new ArrayList<>(BATCH_SIZE);
        List<CommentAspect> aspectBuf = new ArrayList<>(BATCH_SIZE * ASPECT_COUNT);
        int done = 0;

        for (CommentEntity c : comments) {
            Computed computed = compute(c, analyzer, aspectAnalyzer);
            analysisBuf.add(toAnalysisRow(computed));
            aspectBuf.addAll(toAspectRows(computed));

            // 分析结果与方面结果各自按批冲刷，避免任何一个缓冲区无限增长
            if (analysisBuf.size() >= BATCH_SIZE) {
                analysisMapper.insertBatch(analysisBuf);
                analysisBuf.clear();
            }
            if (aspectBuf.size() >= BATCH_SIZE * ASPECT_COUNT) {
                aspectMapper.insertBatch(aspectBuf);
                aspectBuf.clear();
            }

            if (++done % 500 == 0) {
                log.info("预计算进度：{}/{}", done, comments.size());
            }
        }

        // 冲刷尾部不满一批的剩余行
        if (!analysisBuf.isEmpty()) {
            analysisMapper.insertBatch(analysisBuf);
        }
        if (!aspectBuf.isEmpty()) {
            aspectMapper.insertBatch(aspectBuf);
        }

        log.info("全库重跑完成：{} 条评论", comments.size());
        return comments.size();
    }

    /** 单条评论的分析产物（纯内存，尚未落库）。 */
    private record Computed(long commentId, AnalysisResult result, long elapsedMs,
                            String analyzerName, Map<String, AspectResult> aspects) {}

    /** 跑分析器，纯内存计算，不碰数据库。 */
    private Computed compute(CommentEntity comment, SentimentAnalyzer analyzer,
                             AspectAnalyzer aspectAnalyzer) {
        long start = System.currentTimeMillis();
        AnalysisResult result = analyzer.analyze(comment.getText());
        long elapsed = System.currentTimeMillis() - start;
        return new Computed(comment.getId(), result, elapsed, analyzer.name(),
                aspectsOf(result, comment.getText(), aspectAnalyzer));
    }

    /**
     * 取方面结果，能用同一次分析结果就绝不重跑一遍。
     *
     * 语义路径（{@link com.moviereview.aspect.SemanticAspectAnalyzer}）的方面判定
     * **就在刚才那一份 {@link AnalysisResult} 里**，再调一次 {@code analyze()}
     * 等于一条评论付两次模型开销 —— L1 单条约 2.4 秒，全库重跑直接翻倍。
     *
     * 规则路径（L0/L2）必须重跑：它的方面锚定是独立逻辑，
     * 主分析的 {@code aspects()} 字段用的是另一套窗口扫描（见 L0 的 extractAspects），
     * 两者口径不同，混用会让「界面上的维度分」与「评测里的维度分」对不上。
     */
    private Map<String, AspectResult> aspectsOf(AnalysisResult result, String text,
                                                AspectAnalyzer aspectAnalyzer) {
        if (aspectAnalyzer instanceof com.moviereview.aspect.SemanticAspectAnalyzer semantic) {
            return semantic.fromResult(result);
        }
        return aspectAnalyzer.analyze(text);
    }

    private CommentAnalysis toAnalysisRow(Computed computed) {
        CommentAnalysis ca = new CommentAnalysis();
        ca.setCommentId(computed.commentId());
        ca.setPolarity(computed.result().polarity().name());
        ca.setConfidence(computed.result().confidence());
        ca.setTriggerWords(toJson(computed.result().triggerWords()));
        // 记录**实际使用**的分析器名，而不是"我们打算用的那个"
        ca.setAnalyzerName(computed.analyzerName());
        ca.setRawJson(computed.result().rawJson());
        ca.setElapsedMs(computed.elapsedMs());
        ca.setCreatedAt(LocalDateTime.now());
        return ca;
    }

    /** 把一条评论的方面结果摊平成纵表行。 */
    private List<CommentAspect> toAspectRows(Computed computed) {
        List<CommentAspect> rows = new ArrayList<>(computed.aspects().size());
        LocalDateTime now = LocalDateTime.now();
        for (Map.Entry<String, AspectResult> e : computed.aspects().entrySet()) {
            AspectResult ar = e.getValue();
            CommentAspect cas = new CommentAspect();
            cas.setCommentId(computed.commentId());
            cas.setAspectName(e.getKey());
            cas.setMentioned(ar.mentioned());
            cas.setPolarity(ar.polarity().name());
            cas.setConfidence(ar.confidence());
            cas.setSampleCount(ar.sampleCount());
            cas.setTriggerWords(toJson(ar.triggerWords()));
            cas.setCreatedAt(now);
            rows.add(cas);
        }
        return rows;
    }

    /** 对一条评论做分析并落库（覆盖已有结果）。单条路径，不做批量。 */
    public AnalysisOutcome analyzeAndSave(CommentEntity comment) {
        return analyzeAndSave(comment, analyzerRegistry.defaultKey());
    }

    /**
     * 一条评论分析并落库后的完整产物。
     *
     * 为什么要返回整个 outcome 而不是只返回 {@code AnalysisResult}：
     * 控制器既要把极性/置信度回给前端，也要把**同一份**方面分析结果一起回传。
     * 从前控制器自己先跑一遍 analyze、再调这里落库（内部又跑一遍），
     * 一条评论提交要付两次模型开销 —— L2 是 ONNX 推理，这个浪费是实打实的。
     * 现在一次算完、既落库又回传。
     *
     * @param analyzerName 实际使用的分析器名（不是"打算用的那个"）
     */
    public record AnalysisOutcome(AnalysisResult result, String analyzerName,
                                  Map<String, AspectResult> aspects) {}

    /**
     * 对一条评论做分析并落库，用指定的模型。
     *
     * ⚠️ **必须加事务**：这个方法内部是「删旧结果 → 计算 → 插新结果」三步。
     * 没有事务时，若 compute() 抛异常（L1 超时、模型输出异常、OOM 等），
     * 旧结果已经被删掉而新结果没写入 —— **该评论的分析结果会永久丢失**，
     * 且外部只看到一个 500，不知道数据已经坏了。
     *
     * @param modelKey 模型标识；不可用时抛 {@link com.moviereview.sentiment.ModelUnavailableException}
     */
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public AnalysisOutcome analyzeAndSave(CommentEntity comment, String modelKey) {
        // 先解析模型：模型不可用时不该留下任何半截数据
        SentimentAnalyzer analyzer = analyzerRegistry.resolve(modelKey);
        AspectAnalyzer aspectAnalyzer = analyzerRegistry.aspectAnalyzer(modelKey);

        // 先把结果算出来，再动数据库。
        // 顺序很重要：算出异常的（模型超时、输出截断）不应该先删掉旧结果。
        Computed computed = compute(comment, analyzer, aspectAnalyzer);

        // 清掉该评论的旧结果（保证幂等）
        analysisMapper.delete(new LambdaQueryWrapper<CommentAnalysis>()
                .eq(CommentAnalysis::getCommentId, comment.getId()));
        aspectMapper.delete(new LambdaQueryWrapper<CommentAspect>()
                .eq(CommentAspect::getCommentId, comment.getId()));

        analysisMapper.insert(toAnalysisRow(computed));
        for (CommentAspect cas : toAspectRows(computed)) {
            aspectMapper.insert(cas);
        }
        return new AnalysisOutcome(computed.result(), computed.analyzerName(), computed.aspects());
    }

    /** 当前全库分析结果由哪个模型产生（取最近一条落库记录）。 */
    public String currentAnalyzerName() {
        List<CommentAnalysis> rows = analysisMapper.selectList(
                new LambdaQueryWrapper<CommentAnalysis>()
                        .orderByDesc(CommentAnalysis::getId)
                        .last("LIMIT 1"));
        return rows.isEmpty() ? null : rows.get(0).getAnalyzerName();
    }

    // ========== 电影级聚合（详情页用） ==========

    /**
     * 全库「影片 × 维度」的原始计数行。
     *
     * <p>暴露出来是给 {@code MoviePlaylistService} 用的：片单要组装多部片的结构化数据，
     * 若对每部片调 {@link #movieAspects(String)}，一个 8 部片的片单就是 16 条查询。
     * 这里一次拿到全库计数，调用方在内存里按片取用，查询次数与影片数无关。
     *
     * <p>不要直接把它暴露成 HTTP 接口 —— 返回的是原始行，不含维度别名与稳定排序。
     */
    public List<CommentAspectMapper.AspectCountRow> aspectCountsRaw() {
        return aspectMapper.aspectCountsByMovie();
    }

    /**
     * 全库维度矩阵：每部影片 × 每个展示维度的计数与分数（首页用）。
     *
     * 与 {@link #movieAspects(String)} 的区别：那个是单部片的详情页口径，
     * 这个是全库一次算完。**不要用循环调 movieAspects 来拼这张表** —— 那是 40 条查询。
     *
     * 返回结构：
     * <pre>
     * {
     *   "aspects": ["剧情","演技","画面特效","配乐音效","节奏"],
     *   "sufficientThreshold": 10,
     *   "movies": [ { "id":.., "title":.., "positiveRate":.., "commentCount":..,
     *                 "aspects": { "剧情": {sampleCount, positiveCount, neutralCount,
     *                                       negativeCount, smoothedScore, sufficientData}, ... } } ],
     *   "summary": { "totalMovies":.., "totalComments":.., "insufficientCells":..,
     *                "totalCells":.., "maxScore":.., "minScore":.., ... }
     * }
     * </pre>
     *
     * 阈值与详情页统一取 {@code AspectAggregate.sufficientData}（≥10 条），
     * 历史上前端一度另写 ≥20，两个口径打架会让同一维度在一页可信、在另一页不可信。
     */
    public Map<String, Object> aspectMatrix() {        // 一次取出全部影片及其好评统计（复用已有的聚合查询，不再逐部查）
        Map<String, CommentMapper.RatingStat> ratingStats = new HashMap<>();
        for (CommentMapper.RatingStat s : commentMapper.ratingStats()) {
            ratingStats.put(s.getMovieId(), s);
        }
        List<Movie> movies = movieMapper.selectList(
                new LambdaQueryWrapper<Movie>().ne(Movie::getId, MovieService.UNCLASSIFIED_ID));

        // 一次取出全库「影片 × 维度」计数
        Map<String, Map<String, CommentAspectMapper.AspectCountRow>> counted = new HashMap<>();
        for (CommentAspectMapper.AspectCountRow row : aspectMapper.aspectCountsByMovie()) {
            counted.computeIfAbsent(row.getMovieId(), k -> new HashMap<>())
                    .put(row.getAspectName(), row);
        }

        List<Map<String, Object>> movieRows = new ArrayList<>();
        int insufficientCells = 0;
        int totalCells = 0;
        double maxScore = 0;
        double minScore = 100;
        String maxScoreDesc = null;
        Map<String, Integer> sufficientByAspect = new LinkedHashMap<>();
        Map<String, Integer> coveredByAspect = new LinkedHashMap<>();
        Map<String, Integer> mentionsByAspect = new LinkedHashMap<>();
        for (String a : DISPLAYED_ASPECTS) {
            sufficientByAspect.put(a, 0);
            coveredByAspect.put(a, 0);
            mentionsByAspect.put(a, 0);
        }

        for (Movie m : movies) {
            CommentMapper.RatingStat stat = ratingStats.get(m.getId());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", m.getId());
            row.put("title", m.getTitle());
            row.put("posterUrl", m.getPosterUrl());
            row.put("commentCount", m.getCommentCount() == null ? 0 : m.getCommentCount());
            row.put("positiveRate", MovieService.positiveRateOf(stat));

            Map<String, Object> aspectCells = new LinkedHashMap<>();
            for (String aspect : DISPLAYED_ASPECTS) {
                CommentAspectMapper.AspectCountRow c = counted
                        .getOrDefault(m.getId(), Map.of()).get(aspect);
                int total = c == null || c.getTotal() == null ? 0 : c.getTotal().intValue();
                int pos = c == null || c.getPositive() == null ? 0 : c.getPositive().intValue();
                int neg = c == null || c.getNegative() == null ? 0 : c.getNegative().intValue();
                int neu = Math.max(0, total - pos - neg);

                Map<String, Object> cell = new LinkedHashMap<>();
                cell.put("sampleCount", total);
                cell.put("positiveCount", pos);
                cell.put("neutralCount", neu);
                cell.put("negativeCount", neg);
                cell.put("smoothedScore", smoothedScore(pos, total));
                // 与详情页同一门槛：AspectAggregate.sufficientData
                cell.put("sufficientData", com.moviereview.aspect.AspectAggregate.sufficientData(total));
                aspectCells.put(aspect, cell);

                totalCells++;
                if (!com.moviereview.aspect.AspectAggregate.sufficientData(total)) {
                    insufficientCells++;
                }
                if (total > 0) {
                    coveredByAspect.merge(aspect, 1, Integer::sum);
                    mentionsByAspect.merge(aspect, total, Integer::sum);
                    double s = smoothedScore(pos, total);
                    if (s > maxScore) {
                        maxScore = s;
                        maxScoreDesc = m.getTitle() + " · " + aspect;
                    }
                    if (s < minScore) {
                        minScore = s;
                    }
                }
                if (com.moviereview.aspect.AspectAggregate.sufficientData(total)) {
                    sufficientByAspect.merge(aspect, 1, Integer::sum);
                }
            }
            row.put("aspects", aspectCells);
            movieRows.add(row);
        }

        // 首页需要按维度分排序（F 版维度榜），这里直接给出各维度的达标影片降序名单，
        // 免得前端在 100 个格子上再做一遍排序与过滤。
        Map<String, Object> aspectRanks = new LinkedHashMap<>();
        for (String aspect : DISPLAYED_ASPECTS) {
            List<Map<String, Object>> ranked = movieRows.stream()
                    .map(r -> {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> cell = (Map<String, Object>)
                                ((Map<String, Object>) r.get("aspects")).get(aspect);
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("id", r.get("id"));
                        item.put("title", r.get("title"));
                        item.put("sampleCount", cell.get("sampleCount"));
                        item.put("smoothedScore", cell.get("smoothedScore"));
                        item.put("sufficientData", cell.get("sufficientData"));
                        return item;
                    })
                    .filter(i -> ((Number) i.get("sampleCount")).intValue() > 0)
                    .sorted((a, b) -> Double.compare(
                            ((Number) b.get("smoothedScore")).doubleValue(),
                            ((Number) a.get("smoothedScore")).doubleValue()))
                    .toList();
            aspectRanks.put(aspect, ranked);
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalMovies", movies.size());
        summary.put("totalComments", movieRows.stream()
                .mapToInt(r -> (int) r.get("commentCount")).sum());
        summary.put("totalCells", totalCells);
        summary.put("insufficientCells", insufficientCells);
        summary.put("maxScore", maxScore);
        summary.put("minScore", minScore == 100 ? 0.0 : minScore);
        summary.put("maxScoreDesc", maxScoreDesc);
        summary.put("enoughByAspect", sufficientByAspect);
        summary.put("coveredByAspect", coveredByAspect);
        summary.put("mentionsByAspect", mentionsByAspect);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("aspects", DISPLAYED_ASPECTS);
        body.put("sufficientThreshold", (int) com.moviereview.aspect.AspectAggregate.SUFFICIENT_THRESHOLD);
        body.put("movies", movieRows);
        body.put("aspectRanks", aspectRanks);
        body.put("summary", summary);
        return body;
    }

    /**
     * 方面聚合（雷达图数据）。
     *
     * 字段名用 sampleCount（前端读取的字段名），不是 mentionedCount。
     */
    public Map<String, Map<String, Object>> movieAspects(String movieId) {
        List<Long> commentIds = commentIdsOf(movieId);
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        for (String aspect : DISPLAYED_ASPECTS) {
            result.put(aspect, emptyAspect(aspect));
        }
        if (commentIds.isEmpty()) {
            return result;
        }

        List<CommentAspect> rows = aspectMapper.selectList(
                new LambdaQueryWrapper<CommentAspect>().in(CommentAspect::getCommentId, commentIds));

        Map<String, int[]> counters = new LinkedHashMap<>(); // [pos, neu, neg, total]
        for (String a : DISPLAYED_ASPECTS) counters.put(a, new int[4]);

        for (CommentAspect row : rows) {
            if (!Boolean.TRUE.equals(row.getMentioned())) continue;
            int[] c = counters.get(row.getAspectName());
            if (c == null) continue;
            switch (row.getPolarity() == null ? "NEUTRAL" : row.getPolarity()) {
                case "POSITIVE" -> c[0]++;
                case "NEGATIVE" -> c[2]++;
                default -> c[1]++;
            }
            c[3]++;
        }

        for (Map.Entry<String, int[]> e : counters.entrySet()) {
            int[] c = e.getValue();
            int pos = c[0], neu = c[1], neg = c[2], total = c[3];
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("aspectName", e.getKey());
            m.put("sampleCount", total);
            m.put("positiveCount", pos);
            m.put("neutralCount", neu);
            m.put("negativeCount", neg);
            m.put("rawScore", rawScore(pos, total));
            m.put("smoothedScore", smoothedScore(pos, total));
            m.put("sufficientData", com.moviereview.aspect.AspectAggregate.sufficientData(total));
            m.put("polarity", total == 0 ? "NEUTRAL" : (pos >= neg ? "POSITIVE" : "NEGATIVE"));
            result.put(e.getKey(), m);
        }
        return result;
    }

    private Map<String, Object> emptyAspect(String name) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("aspectName", name);
        m.put("sampleCount", 0);
        m.put("positiveCount", 0);
        m.put("neutralCount", 0);
        m.put("negativeCount", 0);
        m.put("rawScore", 0.0);
        m.put("smoothedScore", 50.0);
        m.put("sufficientData", false);
        m.put("polarity", "NEUTRAL");
        return m;
    }

    /**
     * 正面占比（0-100）。复用 AspectAggregate 的实现，避免公式重复。
     *
     * 设为 public 是因为 playlist 包（片单集合分析）也要算同一套分数，
     * 而它不在 com.moviereview.movie 包里 —— 包内可见会让调用方
     * 只能自己再抄一遍公式，那正是"两处口径漂移"的开端。
     */
    public static double rawScore(int positive, int total) {
        return com.moviereview.aspect.AspectAggregate.rawScore(positive, total);
    }

    /** 贝叶斯平滑（小样本向 50 分收缩）。复用 AspectAggregate 的实现。 */
    public static double smoothedScore(int positive, int total) {
        return com.moviereview.aspect.AspectAggregate.smoothedScore(positive, total);
    }

    /**
     * 好评/差评代表句（带置信度和触发词）。
     */
    public List<Map<String, Object>> representativeComments(String movieId, String polarity, int limit) {
        List<Long> commentIds = commentIdsOf(movieId);
        if (commentIds.isEmpty()) return List.of();

        List<CommentAnalysis> analyses = analysisMapper.selectList(
                new LambdaQueryWrapper<CommentAnalysis>()
                        .in(CommentAnalysis::getCommentId, commentIds)
                        .eq(CommentAnalysis::getPolarity, polarity)
                        .orderByDesc(CommentAnalysis::getConfidence)
                        .last("LIMIT " + limit));
        if (analyses.isEmpty()) return List.of();

        Map<Long, String> textById = new HashMap<>();
        for (CommentEntity c : commentMapper.selectBatchIds(
                analyses.stream().map(CommentAnalysis::getCommentId).toList())) {
            textById.put(c.getId(), c.getText());
        }

        List<Map<String, Object>> out = new ArrayList<>();
        for (CommentAnalysis a : analyses) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("text", textById.getOrDefault(a.getCommentId(), ""));
            m.put("confidence", a.getConfidence());
            m.put("triggerWords", fromJsonList(a.getTriggerWords()));
            out.add(m);
        }
        return out;
    }

    /**
     * 关键词（词云数据）。
     */
    public List<Map<String, Object>> keywords(String movieId, int topN) {
        List<String> texts = new ArrayList<>();
        for (CommentEntity c : commentMapper.selectList(
                new LambdaQueryWrapper<CommentEntity>().eq(CommentEntity::getMovieId, movieId))) {
            texts.add(c.getText());
        }
        if (texts.isEmpty()) return List.of();

        List<Keyword> kws = keywordExtractor.extract(texts, topN);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Keyword k : kws) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("word", k.word());
            m.put("weight", k.weight());
            m.put("count", k.count());
            out.add(m);
        }
        return out;
    }

    public long countAnalyzed() {
        return analysisMapper.selectCount(null);
    }

    private List<Long> commentIdsOf(String movieId) {
        return commentMapper.selectList(
                        new LambdaQueryWrapper<CommentEntity>().eq(CommentEntity::getMovieId, movieId))
                .stream().map(CommentEntity::getId).toList();
    }

    private String toJson(List<String> list) {
        try {
            return objectMapper.writeValueAsString(list == null ? List.of() : list);
        } catch (Exception e) {
            return "[]";
        }
    }

    private List<String> fromJsonList(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }
}
