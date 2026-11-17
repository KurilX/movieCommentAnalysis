package com.moviereview.feedback;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 观影建议反馈接口。
 *
 * <p>投票需要登录（要与用户绑定，否则无法防重复、也无法区分谁在说）；
 * 但**统计结果是公开的** —— 它是线上评测数据，前端在详情页要能直接显示
 * 「已有 N 人认为这条建议准」，不该逼人先登录才看得到。
 */
@RestController
@RequestMapping("/api/feedback")
@RequiredArgsConstructor
public class AdviceFeedbackController {

    private final AdviceFeedbackService service;

    private Long currentUserId() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getPrincipal() == null
                || "anonymousUser".equals(auth.getPrincipal())) {
            return null;
        }
        return (Long) auth.getPrincipal();
    }

    /**
     * 某片的反馈统计 + 我的投票状态。
     */
    @GetMapping("/{movieId}")
    public ResponseEntity<?> stats(@PathVariable String movieId) {
        Long uid = currentUserId();
        Map<String, Object> body = new LinkedHashMap<>(service.stats(movieId));
        body.put("myVote", service.myVote(uid, movieId));
        return ResponseEntity.ok(body);
    }

    /**
     * 投票。body: {"agrees": true/false}
     */
    @PostMapping("/{movieId}")
    public ResponseEntity<?> vote(@PathVariable String movieId,
                                  @RequestBody(required = false) Map<String, Object> body) {
        Long uid = currentUserId();
        if (uid == null) {
            return ResponseEntity.status(401).body(Map.of("error", "未登录"));
        }
        Object raw = body == null ? null : body.get("agrees");
        if (raw == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "缺少 agrees 字段"));
        }
        // 只接受布尔或 "true"/"false" 字符串；其他一律拒绝，
        // 不做"非零即真"的模糊转换 —— 那会把误传的字符串当成立场表态。
        Boolean agrees = parse(raw);
        if (agrees == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "agrees 必须是 true 或 false"));
        }

        try {
            Map<String, Object> stats = service.vote(uid, movieId, agrees);
            stats.put("myVote", agrees);
            return ResponseEntity.ok(stats);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    /** 撤销投票。 */
    @DeleteMapping("/{movieId}")
    public ResponseEntity<?> retract(@PathVariable String movieId) {
        Long uid = currentUserId();
        if (uid == null) {
            return ResponseEntity.status(401).body(Map.of("error", "未登录"));
        }
        Map<String, Object> stats = service.retract(uid, movieId);
        stats.put("myVote", null);
        return ResponseEntity.ok(stats);
    }

    /**
     * 全库一致率总览（线上评测）。
     *
     * ⚠️ 路径不能用 /overview：它与 /{movieId} 同级，Spring 会把 "overview"
     * 当成一个 movieId 去匹配，谁先命中取决于注册顺序 —— 那样行为不可预测。
     * 加一段 /stats/overview 彻底避开歧义。
     */
    @GetMapping("/stats/overview")
    public ResponseEntity<?> overview() {
        return ResponseEntity.ok(service.overview());
    }

    private Boolean parse(Object raw) {
        if (raw instanceof Boolean b) {
            return b;
        }
        String s = String.valueOf(raw).trim();
        if ("true".equalsIgnoreCase(s)) {
            return Boolean.TRUE;
        }
        if ("false".equalsIgnoreCase(s)) {
            return Boolean.FALSE;
        }
        return null;
    }
}
