package com.moviereview.playlist;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 片单接口（业务扩展：把多部影片作为集合来分析）。
 *
 * 全部需要登录 —— 片单是私有数据，与公开的 /api/movies/** 不同。
 * 归属校验在 Service 层（requireOwned），Controller 只负责取 userId 与错误映射。
 */
@RestController
@RequestMapping("/api/playlists")
@RequiredArgsConstructor
public class MoviePlaylistController {

    private final MoviePlaylistService playlistService;

    private Long currentUserId() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getPrincipal() == null
                || "anonymousUser".equals(auth.getPrincipal())) {
            return null;
        }
        return (Long) auth.getPrincipal();
    }

    @GetMapping
    public ResponseEntity<?> list() {
        Long uid = currentUserId();
        if (uid == null) {
            return unauthorized();
        }
        List<Map<String, Object>> lists = playlistService.listOf(uid);
        return ResponseEntity.ok(Map.of("playlists", lists, "count", lists.size()));
    }

    @PostMapping
    public ResponseEntity<?> create(@RequestBody Map<String, Object> body) {
        Long uid = currentUserId();
        if (uid == null) {
            return unauthorized();
        }
        try {
            return ResponseEntity.ok(playlistService.create(
                    uid, str(body.get("name")), str(body.get("description"))));
        } catch (IllegalArgumentException e) {
            return badRequest(e);
        }
    }

    @GetMapping("/{id}")
    public ResponseEntity<?> detail(@PathVariable Long id) {
        Long uid = currentUserId();
        if (uid == null) {
            return unauthorized();
        }
        try {
            return ResponseEntity.ok(playlistService.detail(uid, id));
        } catch (PlaylistNotFoundException e) {
            return notFound(e);
        }
    }

    @PutMapping("/{id}")
    public ResponseEntity<?> update(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Long uid = currentUserId();
        if (uid == null) {
            return unauthorized();
        }
        try {
            playlistService.update(uid, id, str(body.get("name")), str(body.get("description")));
            return ResponseEntity.ok(Map.of("message", "已更新"));
        } catch (PlaylistNotFoundException e) {
            return notFound(e);
        } catch (IllegalArgumentException e) {
            return badRequest(e);
        }
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<?> delete(@PathVariable Long id) {
        Long uid = currentUserId();
        if (uid == null) {
            return unauthorized();
        }
        try {
            playlistService.delete(uid, id);
            return ResponseEntity.ok(Map.of("message", "已删除"));
        } catch (PlaylistNotFoundException e) {
            return notFound(e);
        }
    }

    @PostMapping("/{id}/items")
    public ResponseEntity<?> addItem(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Long uid = currentUserId();
        if (uid == null) {
            return unauthorized();
        }
        try {
            playlistService.addItem(uid, id, str(body.get("movieId")));
            return ResponseEntity.ok(Map.of("message", "已加入片单"));
        } catch (PlaylistNotFoundException e) {
            return notFound(e);
        } catch (IllegalArgumentException e) {
            return badRequest(e);
        }
    }

    @DeleteMapping("/{id}/items/{movieId}")
    public ResponseEntity<?> removeItem(@PathVariable Long id, @PathVariable String movieId) {
        Long uid = currentUserId();
        if (uid == null) {
            return unauthorized();
        }
        try {
            playlistService.removeItem(uid, id, movieId);
            return ResponseEntity.ok(Map.of("message", "已移出片单"));
        } catch (PlaylistNotFoundException e) {
            return notFound(e);
        }
    }

    // ========== 错误映射 ==========

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static ResponseEntity<?> unauthorized() {
        return ResponseEntity.status(401).body(Map.of("error", "未登录"));
    }

    private static ResponseEntity<?> notFound(RuntimeException e) {
        return ResponseEntity.status(404).body(Map.of("error", e.getMessage()));
    }

    private static ResponseEntity<?> badRequest(RuntimeException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }
}
