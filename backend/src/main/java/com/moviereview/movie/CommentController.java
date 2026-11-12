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
     *
     * ⚠️ **不要在 Controller 上加 @Transactional**。这里踩过一个很隐蔽的坑：
     *
     * 上一版给本方法加了 @Transactional，本意是让「插评论 + 写分析」成一个原子操作。
     * 结果 L1 不可用时出现 401「未登录」——用户已登录却被要求登录。
     * 真实链路是：
     *   1. analyzeAndSave() 内部调 L1 失败抛异常
     *   2. 外层事务被标记 rollback-only
     *   3. 本方法 catch 住异常并返回 502（这是对的）
     *   4. 但方法正常返回后，Spring 在提交阶段发现 rollback-only，
     *      抛 UnexpectedRollbackException
     *   5. 该异常冒到容器，落进 Spring Security 的异常处理 → 转成 401
     *   → 前端收到 401 就跳登录页
     *
     * 也就是说：**catch 住业务异常并不够，事务已经被污染了**。
     * 只要方法上有事务注解，任何内部异常都会让最终响应变成 500/401，
     * 前面精心返回的 502 根本没有机会发出去。
     *
     * 现在把事务交给真正需要的两层：
     * - 评论插入：单条 insert，本身即原子，不需要外层事务
     * - 分析结果落库：analyzeAndSave 内部已有 @Transactional（先算后删再插）
     *
     * 代价是「评论插入成功但分析失败」会留下一条未被分析的评论。
     * 这是**有意的取舍**：让用户看到明确的「分析服务不可用」，
     * 好过看到「未登录」再被踢去登录页。孤儿评论可以用后台「一键重跑」补算。
     */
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
        AnalysisService.AnalysisOutcome outcome;
        try {
            outcome = analysisService.analyzeAndSave(c,
                    modelKey == null || modelKey.isBlank()
                            ? analyzerRegistry.defaultKey() : modelKey);
        } catch (RuntimeException e) {
            // ⚠️ 必须兜住，否则会闹出「已登录却要求登录」的怪事。
            //
            // 实测踩过两次，症状一样但根因不同：
            // 1. 异常直接冒到容器 → 落进 Spring Security 的异常处理 → 401
            // 2. Controller 上有 @Transactional 时，即使这里 catch 住并返回 502，
            //    外层事务已被标记 rollback-only，提交阶段抛 UnexpectedRollbackException
            //    把 502 覆盖掉，最终仍是 401
            //
            // 现在两处都修了：方法不再带事务注解，异常在此处转成明确的 502。
            //
            // 同时**把刚插入的评论删掉**，不留孤儿数据：
            // 一条没有任何分析结果的评论，在详情页统计里算数、在雷达图里不算，
            // 且预计算只跑一次、永远不会补算，属于"看起来正常但数据是坏的"。
            log.warn("分析失败 model={}，回滚评论 {}：{}", modelKey, c.getId(), e.getMessage());
            try {
                commentMapper.deleteById(c.getId());
            } catch (Exception cleanupError) {
                // 清理失败不该盖住原始错误 —— 用户更需要知道是模型服务的问题
                log.error("清理孤儿评论失败 id={}", c.getId(), cleanupError);
            }
            return ResponseEntity.status(502).body(Map.of(
                    "error", "分析服务暂不可用：" + e.getMessage(),
                    "model", modelKey == null ? analyzerRegistry.defaultKey() : modelKey,
                    "hint", "L1 需要本地大模型代理（LLM_BASE_URL）可访问；"
                            + "L0/L2 为本地推理，不受影响。"));
        }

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
