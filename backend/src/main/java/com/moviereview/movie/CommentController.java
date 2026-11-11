package com.moviereview.movie;

import com.moviereview.aspect.AspectAnalyzer;
import com.moviereview.aspect.AspectResult;
import com.moviereview.sentiment.AnalysisResult;
import com.moviereview.sentiment.AnalyzerRegistry;
import com.moviereview.sentiment.SentimentAnalyzer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 评论接口（05 号工单）。
 *
 * 提交评论 → 实时分析 → 落库。
 * 实时执行（不走预计算），这是答辩现场唯一有交互冲击力的环节。
 */
@Slf4j
@RestController
@RequestMapping("/api/comments")
@RequiredArgsConstructor
public class CommentController {

    private final CommentMapper commentMapper;
    private final AnalysisService analysisService;
    private final MovieMapper movieMapper;

    /**
     * 分析器注册表。
     *
     * 这里以前是 {@code new L0RuleSentimentAnalyzer()}，而且请求体的 {@code model}
     * 字段**从来没被读过** —— 前端选 L2、选 L1，拿回来的都是 L0 的结果，
     * 响应里还写着 "L0-rule"。这正是本工单要修的东西。
     */
    private final AnalyzerRegistry analyzerRegistry;

    /** 未指定电影的评论归到这里（保证一定落库，不丢数据）。 */
    static final String UNCLASSIFIED_MOVIE = "M_unclassified";

    /** 异步结果暂存（L1 预留；内存实现，P0 够用）。 */
    private final Map<String, Object> asyncResults = new ConcurrentHashMap<>();

    /** 确保"未分类"占位电影存在。 */
    private void ensureUnclassifiedMovie() {
        if (movieMapper.selectById(UNCLASSIFIED_MOVIE) != null) return;
        var m = new com.moviereview.movie.Movie();
        m.setId(UNCLASSIFIED_MOVIE);
        m.setTitle("未分类评论");
        m.setCommentCount(0);
        m.setCreatedAt(LocalDateTime.now());
        movieMapper.insert(m);
    }

    /**
     * 提交评论并实时分析。
     */
    /**
     * 提交评论并实时分析。
     *
     * ⚠️ **方法级事务**：这里做两件写操作 —— 插入评论、写入分析结果。
     * 不加事务的话，若分析阶段失败（L1 超时、模型异常），会留下一条
     * 「评论存在但没有分析结果」的孤儿数据：详情页统计里它算一条评论，
     * 但情感分布和雷达图都不含它，且再也不会被分析到（预计算只跑一次）。
     *
     * 注意模型可用性校验放在事务可以正常工作的位置 —— 校验失败时直接返回 400，
     * 不进入任何写操作，也就不需要回滚。
     */
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    @PostMapping("/analyze")
    public ResponseEntity<?> analyze(@RequestBody Map<String, Object> body) {
        String text = body.get("text") == null ? null : String.valueOf(body.get("text"));
        String movieId = body.get("movieId") == null ? null : String.valueOf(body.get("movieId"));
        String modelKey = body.get("model") == null ? null : String.valueOf(body.get("model"));

        if (text == null || text.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "评论文本不能为空"));
        }
        if (text.length() > 500) {
            return ResponseEntity.badRequest().body(Map.of("error", "评论不能超过 500 字"));
        }

        // 真的按请求的模型选路。不可用就报错 —— 绝不静默换成 L0 顶替。
        SentimentAnalyzer analyzer;
        AspectAnalyzer aspectAnalyzer;
        try {
            analyzer = analyzerRegistry.resolve(modelKey);
            aspectAnalyzer = analyzerRegistry.aspectAnalyzer(modelKey);
        } catch (com.moviereview.sentiment.UnknownModelException e) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", e.getMessage(),
                    "supportedModels", analyzerRegistry.supportedKeys()));
        } catch (com.moviereview.sentiment.ModelUnavailableException e) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", e.getMessage(),
                    "availableModels", analyzerRegistry.availableKeys()));
        }

        // 落库：没有 movieId 时归到"未分类"电影，保证提交的评论一定被持久化
        String targetMovie = (movieId == null || movieId.isBlank()) ? UNCLASSIFIED_MOVIE : movieId;
        if (UNCLASSIFIED_MOVIE.equals(targetMovie)) {
            ensureUnclassifiedMovie();
        }
        CommentEntity c = new CommentEntity();
        c.setMovieId(targetMovie);
        c.setText(text);
        c.setAuthor(currentUsername());
        c.setLikeCount(0);
        c.setCreatedAt(LocalDateTime.now());
        commentMapper.insert(c);

        // 一次算完，既落库又回传。从前这里先调 analyzer.analyze() 生成响应、
        // 再调 analyzeAndSave() 落库（内部又跑一遍），一条提交付两次模型开销。
        // 现在响应里的极性与落库的极性必然是同一次计算的结果，不会出现两处不一致。
        AnalysisService.AnalysisOutcome outcome = analysisService.analyzeAndSave(c,
                modelKey == null || modelKey.isBlank() ? analyzerRegistry.defaultKey() : modelKey);

        String taskId = UUID.randomUUID().toString();
        Map<String, Object> payload = toPayload(outcome, text);
        asyncResults.put(taskId, payload);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("result", payload);
        response.put("taskId", taskId);
        return ResponseEntity.ok(response);
    }

    /**
     * 查询异步结果（L1 预留）。
     */
    @GetMapping("/result/{taskId}")
    public ResponseEntity<?> result(@PathVariable String taskId) {
        Object cached = asyncResults.get(taskId);
        if (cached == null) {
            return ResponseEntity.ok(Map.of("result", Map.of()));
        }
        return ResponseEntity.ok(Map.of("result", cached));
    }

    private Map<String, Object> toPayload(AnalysisService.AnalysisOutcome outcome, String text) {
        AnalysisResult result = outcome.result();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("text", text);
        payload.put("polarity", result.polarity().name());
        payload.put("confidence", result.confidence());
        payload.put("triggerWords", result.triggerWords());
        // 实际使用者的名字，不是"我们打算用的那个"
        payload.put("analyzerName", outcome.analyzerName());
        payload.put("llmAvailable", analyzerRegistry.llmAvailable());

        // 直接复用落库时算出的方面结果，不再重跑一遍
        Map<String, Object> aspects = new LinkedHashMap<>();
        for (Map.Entry<String, AspectResult> e : outcome.aspects().entrySet()) {
            AspectResult ar = e.getValue();
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("mentioned", ar.mentioned());
            a.put("polarity", ar.polarity().name());
            a.put("confidence", ar.confidence());
            a.put("sampleCount", ar.sampleCount());
            a.put("triggerWords", ar.triggerWords());
            aspects.put(e.getKey(), a);
        }
        payload.put("aspects", aspects);
        return payload;
    }

    private String currentUsername() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getPrincipal() == null) return "匿名";
        Object p = auth.getPrincipal();
        return p instanceof Long ? "用户" + p : String.valueOf(p);
    }
}
