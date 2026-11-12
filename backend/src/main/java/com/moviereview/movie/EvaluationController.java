package com.moviereview.movie;

import com.moviereview.evaluation.EvaluationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 评测接口（论文实验章节的数据出口）。
 *
 * 为什么要有这组接口：`Evaluator` 与 `ThetaSensitivityAnalyzer` 早就写好了、
 * 也有单测，但**没有任何 HTTP 出口** —— 于是后台那张「模型效果对比」
 * 只能画一张写死 {@code [0.374, null, null]} 的假图。
 * 论文里要引用的数字，必须是从系统里点出来的，不是文档里抄的。
 *
 * 接口分层（全部 ADMIN 权限）：
 * - {@code GET  /api/admin/evaluation/eval-set}      评测集是什么、多少条、分布如何
 * - {@code POST /api/admin/evaluation/compare}       多模型对比（同步）
 * - {@code POST /api/admin/evaluation/compare-async} 多模型对比（异步，L1 用）
 * - {@code GET  /api/admin/evaluation/job/{taskId}}  异步任务状态
 * - {@code POST /api/admin/evaluation/theta}         θ 敏感性曲线（L2）
 */
@RestController
@RequestMapping("/api/admin/evaluation")
@RequiredArgsConstructor
public class EvaluationController {

    private final EvaluationService evaluationService;

    /**
     * 直接持有注册表，只为了在提交异步任务前做一次"认得且可用"的校验。
     * 让 Service 再对外暴露一个 resolve 代理没必要 —— 注册表本来就是装配的唯一入口。
     */
    private final com.moviereview.sentiment.AnalyzerRegistry analyzerRegistry;

    private final com.moviereview.evaluation.AspectEvaluationService aspectEvaluationService;

    /** 方面级评测用的标注集（与 AI 标注产出同一文件，只取 quality=ok 且 reviewed=true 的行）。 */
    @org.springframework.beans.factory.annotation.Value(
            "${app.analysis.annotation.output-path:../data/annotations/annotation-ai-draft.csv}")
    private String aspectAnnotationPath;

    /**
     * 方面级评测：在人工复核过的标注集上算 per-aspect P/R/F1。
     *
     * 与文档级评测的区别：文档级只看整条评论的正/中/负，
     * 这里看六个方面各自判得准不准 —— 这才是「方面级」系统的核心指标。
     *
     * 返回两种口径（strict / withUnmentioned），必须并列报告，理由见 Service 注释。
     * 同时返回隐式方面检测率 —— 规则锚定在构造上抓不到的表达占多少。
     */
    @PostMapping("/aspect")
    public ResponseEntity<?> aspect(@RequestBody(required = false) Map<String, Object> body) {
        String modelKey = body == null || body.get("model") == null
                ? analyzerRegistry.defaultKey() : String.valueOf(body.get("model"));
        int limit = readInt(body, "limit", 0);
        Path dataset = Path.of(aspectAnnotationPath);
        if (!java.nio.file.Files.exists(dataset)) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "标注集不存在：" + dataset.toAbsolutePath()
                            + "（先跑 AI 批量标注并人工复核）"));
        }
        try {
            return ResponseEntity.ok(aspectEvaluationService.evaluate(modelKey, dataset, limit));
        } catch (com.moviereview.sentiment.UnknownModelException
                 | com.moviereview.sentiment.ModelUnavailableException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    /** 评测集信息：路径、样本数、三类分布、金标准来历。 */
    @GetMapping("/eval-set")
    public ResponseEntity<?> evalSet() {
        return ResponseEntity.ok(evaluationService.evalSetInfo());
    }

    /**
     * 多模型对比（同步）。
     *
     * 只适合 L0/L2。L1 单条约 3.6 秒，240 条要十几分钟 ——
     * 同步调用会先拖死 Tomcat 线程再超时。估算超阈值的请求会被明确拒绝并提示改用异步接口，
     * 而不是让浏览器干等。
     */
    @PostMapping("/compare")
    public ResponseEntity<?> compare(@RequestBody(required = false) Map<String, Object> body) {
        List<String> models = readModels(body);
        int limit = readInt(body, "limit", 0);

        try {
            int sampleCount = limit > 0 ? limit : estimatedSampleCount();
            if (evaluationService.needsAsync(models, sampleCount)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("error", "该组合预计耗时过长，请改用异步接口 POST /compare-async");
                m.put("estimatedMs", evaluationService.estimateMillis(models, sampleCount));
                return ResponseEntity.badRequest().body(m);
            }
            return ResponseEntity.ok(evaluationService.compare(models, limit));
        } catch (com.moviereview.sentiment.UnknownModelException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (com.moviereview.sentiment.ModelUnavailableException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    /** 多模型对比（异步）。立即返回 taskId，前端轮询。 */
    @PostMapping("/compare-async")
    public ResponseEntity<?> compareAsync(@RequestBody(required = false) Map<String, Object> body) {
        List<String> models = readModels(body);
        int limit = readInt(body, "limit", 0);
        // 提交前只做一次"解析"校验：确认模型标识认识且当前可用。
        // 不要在这里跑一遍评测来探活 —— 那等于把评测成本翻倍。
        try {
            validationProbe(models);
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
        }
        String taskId = evaluationService.submitAsync(models, limit);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("taskId", taskId);
        m.put("state", "RUNNING");
        m.put("pollUrl", "/api/admin/evaluation/job/" + taskId);
        return ResponseEntity.ok(m);
    }

    /** 只校验模型可用性，不跑分析。 */
    private void validationProbe(List<String> models) {
        if (models == null) {
            return;
        }
        for (String key : models) {
            analyzerRegistry.resolve(key);
        }
    }

    /** 异步任务状态。 */
    @GetMapping("/job/{taskId}")
    public ResponseEntity<?> job(@PathVariable String taskId) {
        var job = evaluationService.job(taskId);
        if (job == null) {
            return ResponseEntity.status(404).body(Map.of("error", "任务不存在：" + taskId));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("taskId", taskId);
        m.put("state", job.state.get());
        m.put("elapsedMs", job.elapsedMs);
        if (job.error.get() != null) {
            m.put("error", job.error.get());
        }
        if (job.report.get() != null) {
            m.put("report", job.report.get());
        }
        return ResponseEntity.ok(m);
    }

    /** θ 敏感性曲线（需 L2）。 */
    @PostMapping("/theta")
    public ResponseEntity<?> theta(@RequestBody(required = false) Map<String, Object> body) {
        int limit = readInt(body, "limit", 120);
        try {
            return ResponseEntity.ok(evaluationService.thetaSensitivity(limit));
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    private List<String> readModels(Map<String, Object> body) {
        if (body == null || body.get("models") == null) {
            return List.of();
        }
        Object raw = body.get("models");
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        return list.stream().map(String::valueOf).toList();
    }

    private int readInt(Map<String, Object> body, String key, int fallback) {
        if (body == null || body.get(key) == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(String.valueOf(body.get(key)));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** 估算样本量（用于判断要不要异步）。 */
    private int estimatedSampleCount() {
        Object v = evaluationService.evalSetInfo().get("sampleCount");
        return v instanceof Integer i ? i : 240;
    }
}
