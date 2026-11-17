package com.moviereview.movie;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 电影接口。
 *
 * 路径与前端 api.js 严格对齐。
 */
@RestController
@RequestMapping("/api/movies")
@RequiredArgsConstructor
public class MovieController {

    private final MovieService movieService;
    private final AnalysisService analysisService;
    private final ViewingAdviceService viewingAdviceService;
    private final SimilarMovieService similarMovieService;
    private final RankingService rankingService;

    /**
     * 电影列表。
     */
    @GetMapping
    public ResponseEntity<?> list(@RequestParam(required = false) String sort,
                                  @RequestParam(required = false) String q) {
        return ResponseEntity.ok(Map.of("movies", movieService.list(sort, q)));
    }

    /**
     * 全库维度矩阵（首页用）。
     *
     * 首页要一屏展示「20 部 × 5 维」的热力矩阵，逐部调 /{id}/analyze 会是 20 次请求；
     * 这里一次返回全部格子 + 各维度排名 + 汇总统计。
     *
     * 放在 /{id} 之前不影响路由（Spring 会优先匹配具体路径段数更多的模式，
     * 且 "matrix" 不会被当作 id 命中 /{id}/... 的子路径）。
     */
    @GetMapping("/matrix")
    public ResponseEntity<?> matrix() {
        return ResponseEntity.ok(analysisService.aspectMatrix());
    }

    /**
     * 电影详情（含情感分布）。
     */
    @GetMapping("/{id}")
    public ResponseEntity<?> detail(@PathVariable String id) {
        Movie movie = movieService.findById(id);
        if (movie == null) {
            return ResponseEntity.status(404).body(Map.of("error", "电影不存在"));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", movie.getId());
        m.put("title", movie.getTitle());
        m.put("director", movie.getDirector());
        m.put("actors", movie.getActors());
        m.put("year", movie.getReleaseYear());
        m.put("posterUrl", movie.getPosterUrl());
        m.put("synopsis", movie.getSynopsis());
        m.put("sentimentDistribution", movieService.sentimentDistribution(id));
        return ResponseEntity.ok(Map.of("movie", m));
    }

    /**
     * 方面雷达图 + 好评差评代表句（03 号工单）。
     *
     * 注意：字段名是 sampleCount（前端读取的名字），不是 mentionedCount。
     */
    @GetMapping("/{id}/analyze")
    public ResponseEntity<?> analyze(@PathVariable String id) {
        if (movieService.findById(id) == null) {
            return ResponseEntity.status(404).body(Map.of("error", "电影不存在"));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("aspects", analysisService.movieAspects(id));
        body.put("positiveComments", analysisService.representativeComments(id, "POSITIVE", 10));
        body.put("negativeComments", analysisService.representativeComments(id, "NEGATIVE", 10));
        return ResponseEntity.ok(body);
    }

    /**
     * 观影建议：把分析结果转成"值不值得看"的结论。
     *
     * 与 /analyze 的区别：那个接口给的是**数据**（六维分数、代表评论），
     * 这个接口给的是**结论**（推荐与否、亮点短板、适合谁看、可信度多高）。
     *
     * 论文开题报告的落点是「辅助观众快速判断各维度优劣」，只有 /analyze 的图表
     * 兑现不了这一条 —— 用户看完图还得自己加权。
     */
    @GetMapping("/{id}/advice")
    public ResponseEntity<?> advice(@PathVariable String id) {
        if (movieService.findById(id) == null) {
            return ResponseEntity.status(404).body(Map.of("error", "电影不存在"));
        }
        return ResponseEntity.ok(viewingAdviceService.advice(
                movieService.sentimentDistribution(id),
                analysisService.movieAspects(id)));
    }

    /**
     * 相似影片（基于五维向量，不需要用户行为数据）。
     *
     * 与 /{id}/analyze 的区别：那个回答「这部片自己怎么样」，
     * 这个回答「还有哪部片的维度结构跟它像」。
     *
     * 算法用中心化余弦而非普通余弦 —— 五维分数都在 40–85 的窄区间，
     * 普通余弦对任意两部片都给出 0.99+，没有区分度。详见 SimilarMovieService。
     */
    @GetMapping("/{id}/similar")
    public ResponseEntity<?> similar(@PathVariable String id,
                                     @RequestParam(required = false, defaultValue = "6") int limit) {
        if (movieService.findById(id) == null) {
            return ResponseEntity.status(404).body(Map.of("error", "电影不存在"));
        }
        Map<String, Object> body = similarMovieService.findSimilar(id, limit);
        if (body == null) {
            return ResponseEntity.status(404).body(Map.of("error", "电影不存在"));
        }
        return ResponseEntity.ok(body);
    }

    /**
     * 全库榜单。
     *
     * 只做「维度榜」与「结构榜」，不做热度榜 —— author 只有 2 个、
     * like_count 全为 0、created_at 只有 5 个导入日期，
     * 任何「热」「活跃」类排行都会是假数据。
     */
    @GetMapping("/rankings")
    public ResponseEntity<?> rankings() {
        return ResponseEntity.ok(rankingService.rankings());
    }

    /**
     * 关键词（04 号工单）。
     */
    @GetMapping("/{id}/keywords")
    public ResponseEntity<?> keywords(@PathVariable String id) {
        if (movieService.findById(id) == null) {
            return ResponseEntity.status(404).body(Map.of("error", "电影不存在"));
        }
        return ResponseEntity.ok(Map.of("keywords", analysisService.keywords(id, 30)));
    }
}
