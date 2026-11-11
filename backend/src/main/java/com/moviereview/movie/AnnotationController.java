package com.moviereview.movie;

import com.moviereview.evaluation.AiAnnotationService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * AI 预标注接口。
 *
 * 与评测接口共用同一套 L1 端点配置，不引入第二套凭据。
 *
 * 定位必须说清楚：产出的是**给人工复核的草稿**，不是金标准。
 * 文件里带 source=AI 与 reviewed=false 两列，人工复核后才允许进评测 ——
 * 否则就成了「用 L1 标的数据去评测 L1」，循环论证。
 */
@RestController
@RequestMapping("/api/admin/annotation")
@RequiredArgsConstructor
public class AnnotationController {

    private final AiAnnotationService aiAnnotationService;

    @Value("${app.analysis.annotation.template-path:../data/annotations/annotation-template.csv}")
    private String templatePath;

    @Value("${app.analysis.annotation.output-path:../data/annotations/annotation-ai-draft.csv}")
    private String outputPath;

    /** AI 标注是否可用，以及当前用的是哪个模型（与评测一致）。 */
    @GetMapping("/status")
    public ResponseEntity<?> status() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("available", aiAnnotationService.available());
        m.put("reason", aiAnnotationService.unavailableReason());
        m.put("templatePath", Path.of(templatePath).toAbsolutePath().toString());
        m.put("outputPath", Path.of(outputPath).toAbsolutePath().toString());
        return ResponseEntity.ok(m);
    }

    /**
     * 对单条文本试标（不落盘）。
     *
     * 用来看 AI 的标注质量：先试 5-10 条，觉得可用再跑整批。
     * 直接跑 300 条要 18 分钟，试标是这个流程里最该有的一步。
     */
    @PostMapping("/preview")
    public ResponseEntity<?> preview(@RequestBody Map<String, Object> body) {
        String text = body.get("text") == null ? null : String.valueOf(body.get("text"));
        if (text == null || text.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "text 不能为空"));
        }
        if (!aiAnnotationService.available()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", aiAnnotationService.unavailableReason()));
        }
        try {
            return ResponseEntity.ok(aiAnnotationService.annotateOne("preview", text));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    /** 启动批量标注（异步）。 */
    @PostMapping("/batch")
    public ResponseEntity<?> batch(@RequestBody(required = false) Map<String, Object> body) {
        if (!aiAnnotationService.available()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", aiAnnotationService.unavailableReason()));
        }
        int limit = 0;
        if (body != null && body.get("limit") != null) {
            try {
                limit = Integer.parseInt(String.valueOf(body.get("limit")));
            } catch (NumberFormatException ignored) {
                limit = 0;
            }
        }
        Path tmpl = Path.of(templatePath);
        if (!java.nio.file.Files.exists(tmpl)) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "标注模板不存在：" + tmpl.toAbsolutePath()
                            + "（运行 data/scripts/build_annotation_set.py 生成）"));
        }
        String taskId = aiAnnotationService.submitBatch(tmpl, Path.of(outputPath), limit);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("taskId", taskId);
        m.put("state", "RUNNING");
        m.put("pollUrl", "/api/admin/annotation/job/" + taskId);
        return ResponseEntity.ok(m);
    }

    /** 查询批量任务进度。 */
    @GetMapping("/job/{taskId}")
    public ResponseEntity<?> job(@PathVariable String taskId) {
        var job = aiAnnotationService.job(taskId);
        if (job == null) {
            return ResponseEntity.status(404).body(Map.of("error", "任务不存在：" + taskId));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("taskId", taskId);
        m.put("state", job.state.get());
        m.put("total", job.total);
        m.put("done", job.done);
        m.put("succeeded", job.succeeded);
        m.put("failed", job.failed);
        m.put("outputPath", job.outputPath);
        if (job.error.get() != null) {
            m.put("error", job.error.get());
        }
        return ResponseEntity.ok(m);
    }
}
