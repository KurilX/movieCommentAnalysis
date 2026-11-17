package com.moviereview.report;

import com.moviereview.movie.AnalysisService;
import com.moviereview.movie.Movie;
import com.moviereview.movie.MovieService;
import com.moviereview.movie.ViewingAdviceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 分析报告导出。
 *
 * <p><b>为什么单独一个 Controller</b>：导出的产物是二进制附件（Content-Disposition:
 * attachment），和 MovieController 里那批返回 JSON 的接口混在一起会让异常处理、
 * 缓存头、内容协商都变复杂。分组更清楚。
 *
 * <p><b>为什么用 GET 而不是 POST</b>：报告是幂等的只读产物，用 GET 才能让浏览器
 * 直接下载（&lt;a href&gt; 或 window.open），不必在前端拼一次 blob 再触发下载。
 * 代价是 URL 里带不了复杂参数 —— 单部报告正好不需要。
 */
@Slf4j
@RestController
@RequestMapping("/api/reports")
@RequiredArgsConstructor
public class ReportController {

    private final MovieService movieService;
    private final AnalysisService analysisService;
    private final ViewingAdviceService viewingAdviceService;
    private final PdfReportService pdfReportService;
    private final com.moviereview.playlist.MoviePlaylistService playlistService;

    /**
     * 单部影片的分析报告（PDF 附件）。
     */
    @GetMapping("/movies/{id}")
    public ResponseEntity<?> movieReport(@PathVariable String id) {
        Movie movie = movieService.findById(id);
        if (movie == null) {
            return ResponseEntity.status(404)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("error", "电影不存在"));
        }

        Map<String, Integer> dist = movieService.sentimentDistribution(id);
        Map<String, Map<String, Object>> aspects = analysisService.movieAspects(id);
        Map<String, Object> advice = viewingAdviceService.advice(dist, aspects);

        List<Map<String, Object>> keywords = analysisService.keywords(id, 24);
        List<Map<String, Object>> positives =
                analysisService.representativeComments(id, "POSITIVE", 6);
        List<Map<String, Object>> negatives =
                analysisService.representativeComments(id, "NEGATIVE", 6);

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", movie.getId());
        m.put("title", movie.getTitle());

        try {
            byte[] pdf = pdfReportService.movieReport(
                    m, dist, advice, aspects, keywords, positives, negatives);
            return attachment(pdf, safeName(movie.getTitle(), "movie-" + id) + "-分析报告.pdf");
        } catch (ReportGenerationException e) {
            // 500 + 可读原因。绝不能返回 200 空文件 —— 用户会下载到一个 0 字节的 .pdf，
            // 打开失败而无从知道原因。
            log.warn("生成报告失败 movieId={}：{}", id, e.getMessage());
            return ResponseEntity.status(500)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("error", e.getMessage()));
        }
    }

    /** 构造下载响应：附件 + 文件名（含中文需 RFC 5987 编码）。 */
    ResponseEntity<byte[]> attachment(byte[] body, String filename) {        String encoded = URLEncoder.encode(filename, StandardCharsets.UTF_8)
                .replace("+", "%20");
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_PDF);
        headers.setContentLength(body.length);
        // 同时给 filename 与 filename*：老浏览器读前者，现代浏览器优先用后者（能正确处理中文）
        headers.set(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"" + encoded + "\"; filename*=UTF-8''" + encoded);
        // 报告是即时产物，不让浏览器缓存（否则改了分析结果仍下载到旧文件）
        headers.setCacheControl("no-store");
        return ResponseEntity.ok().headers(headers).body(body);
    }

    /**
     * 片单报告（PDF 附件）。
     *
     * 需要登录且必须是自己的片单 —— 片单是私有数据，不像单部影片报告那样公开。
     * 归属校验交给 playlistService（它统一按「不存在」回应他人片单）。
     */
    @GetMapping("/playlists/{id}")
    public ResponseEntity<?> playlistReport(@PathVariable Long id) {
        var auth = org.springframework.security.core.context.SecurityContextHolder
                .getContext().getAuthentication();
        Long uid = auth == null || auth.getPrincipal() == null
                || "anonymousUser".equals(auth.getPrincipal()) ? null : (Long) auth.getPrincipal();
        if (uid == null) {
            return ResponseEntity.status(401)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("error", "未登录"));
        }

        Map<String, Object> detail;
        try {
            detail = playlistService.detail(uid, id);
        } catch (com.moviereview.playlist.PlaylistNotFoundException e) {
            return ResponseEntity.status(404)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("error", e.getMessage()));
        }

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> movies = (List<Map<String, Object>>) detail.get("movies");
        if (movies == null || movies.isEmpty()) {
            return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("error", "片单里还没有影片，无法生成报告"));
        }

        String name = String.valueOf(detail.get("name"));
        try {
            byte[] pdf = pdfReportService.playlistReport(name, movies);
            return attachment(pdf, safeName(name, "片单-" + id) + "-分析报告.pdf");
        } catch (ReportGenerationException e) {
            log.warn("生成片单报告失败 id={}：{}", id, e.getMessage());
            return ResponseEntity.status(500)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("error", e.getMessage()));
        }
    }

    /**
     * 文件名清洗。
     *
     * Windows 文件名不能含 \ / : * ? " < > |，而片名里常有「哈利·波特与死亡圣器(下)」
     * 这类括号与间隔号 —— 竖线、斜杠必须替换掉，否则下载会失败或被截断。
     */
    String safeName(String title, String fallback) {
        if (title == null || title.isBlank()) {
            return fallback;
        }
        String zh = title;
        var m = java.util.regex.Pattern.compile("[A-Za-z]").matcher(title);
        if (m.find() && m.start() > 0) {
            zh = title.substring(0, m.start()).trim();
        }
        String cleaned = zh.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "").trim();
        if (cleaned.isEmpty()) {
            return fallback;
        }
        return cleaned.length() > 40 ? cleaned.substring(0, 40) : cleaned;
    }
}
