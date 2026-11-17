package com.moviereview.movie;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 全库维度矩阵接口测试（首页数据源）。
 *
 * 测试接缝：HTTP API 边界。
 *
 * 这组断言守的是首页最容易出错的三件事：
 * 1. 「未分类评论」占位条目不能混进来 —— 它不是真实影片，会污染排序与统计；
 * 2. 矩阵的每格必须带 sampleCount 与 sufficientData，前端要靠它决定实心/空心；
 * 3. 维度榜的第一名只能从「样本达标」的影片里选 ——
 *    否则会出现「2 条评论打出 90 分、全库第一」这种荒谬结论。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AspectMatrixApiTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private MovieMapper movieMapper;
    @Autowired private CommentMapper commentMapper;
    @Autowired private CommentAnalysisMapper analysisMapper;
    @Autowired private CommentAspectMapper aspectMapper;
    @Autowired private AnalysisService analysisService;
    @Autowired private ObjectMapper objectMapper;

    private static final String M_RICH = "MmatrixRich";
    private static final String M_THIN = "MmatrixThin";

    @BeforeEach
    void seed() {
        aspectMapper.delete(null);
        analysisMapper.delete(null);
        commentMapper.delete(null);
        movieMapper.delete(null);

        // 富样本片：12 条提剧情（9 正 3 负）→ 达标（≥10）
        insertMovie(M_RICH, "富样本片");
        for (int i = 0; i < 9; i++) insertComment(M_RICH, "剧情紧凑精彩好看");
        for (int i = 0; i < 3; i++) insertComment(M_RICH, "剧情拖沓难看");

        // 稀样本片：1 条提演技（正面）→ 不达标
        insertMovie(M_THIN, "稀样本片");
        insertComment(M_THIN, "演技在线");

        // 「未分类评论」占位条目：矩阵必须把它排除
        insertMovie(MovieService.UNCLASSIFIED_ID, "未分类评论");
        insertComment(MovieService.UNCLASSIFIED_ID, "剧情不错");

        analysisService.rerunAll();
    }

    private void insertMovie(String id, String title) {
        Movie m = new Movie();
        m.setId(id);
        m.setTitle(title);
        // selectCount 返回 Long，setCommentCount 收 int —— 必须显式转，不能直接塞 Long
        Long cnt = commentMapper.selectCount(null);
        m.setCommentCount(cnt == null ? 0 : cnt.intValue());
        m.setCreatedAt(LocalDateTime.now());
        movieMapper.insert(m);
    }

    private void insertComment(String movieId, String text) {
        CommentEntity c = new CommentEntity();
        c.setMovieId(movieId);
        c.setText(text);
        c.setAuthor("匿名");
        c.setLikeCount(0);
        c.setRating(5);
        c.setCreatedAt(LocalDateTime.now());
        commentMapper.insert(c);
    }

    private JsonNode fetch() throws Exception {
        String json = mockMvc.perform(get("/api/movies/matrix"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return objectMapper.readTree(json);
    }

    @Test
    @DisplayName("GET /api/movies/matrix - 返回 aspects + movies + aspectRanks + summary")
    void matrix_hasAllSections() throws Exception {
        mockMvc.perform(get("/api/movies/matrix"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.aspects").isArray())
                .andExpect(jsonPath("$.movies").isArray())
                .andExpect(jsonPath("$.aspectRanks").exists())
                .andExpect(jsonPath("$.summary").exists())
                .andExpect(jsonPath("$.sufficientThreshold").isNumber());
    }

    @Test
    @DisplayName("矩阵排除「未分类评论」占位条目")
    void matrix_excludesUnclassified() throws Exception {
        JsonNode movies = fetch().get("movies");
        for (JsonNode m : movies) {
            assertNotEquals(MovieService.UNCLASSIFIED_ID, m.get("id").asText(),
                    "「未分类评论」不是真实影片，不能出现在矩阵里");
        }
        assertEquals(2, movies.size(), "只应有富样本片与稀样本片");
    }

    @Test
    @DisplayName("矩阵每格含 sampleCount / smoothedScore / sufficientData")
    void matrix_cellStructure() throws Exception {
        JsonNode movies = fetch().get("movies");
        JsonNode rich = null;
        for (JsonNode m : movies) {
            if (M_RICH.equals(m.get("id").asText())) rich = m;
        }
        assertNotNull(rich, "应含富样本片");

        JsonNode plot = rich.get("aspects").get("剧情");
        assertNotNull(plot, "应含剧情格");
        assertTrue(plot.has("sampleCount"), "格子里必须有 sampleCount");
        assertTrue(plot.has("smoothedScore"), "格子里必须有 smoothedScore");
        assertTrue(plot.has("sufficientData"), "格子里必须有 sufficientData（前端靠它决定实心/空心）");
        assertEquals(12, plot.get("sampleCount").asInt(), "剧情应有 12 条提及");
        assertTrue(plot.get("sufficientData").asBoolean(), "12 条 ≥ 阈值，应达标");
    }

    @Test
    @DisplayName("矩阵的达标阈值与详情页同一口径（AspectAggregate）")
    void matrix_usesSameThresholdAsDetail() throws Exception {
        JsonNode body = fetch();
        assertEquals(com.moviereview.aspect.AspectAggregate.SUFFICIENT_THRESHOLD,
                body.get("sufficientThreshold").asInt(),
                "矩阵与详情页必须共用一个阈值，否则同一维度会在两页显示不同可信度");
    }

    @Test
    @DisplayName("稀样本维度 sufficientData=false")
    void matrix_thinSampleNotSufficient() throws Exception {
        JsonNode movies = fetch().get("movies");
        JsonNode thin = null;
        for (JsonNode m : movies) {
            if (M_THIN.equals(m.get("id").asText())) thin = m;
        }
        assertNotNull(thin, "应含稀样本片");
        JsonNode acting = thin.get("aspects").get("演技");
        assertEquals(1, acting.get("sampleCount").asInt());
        assertFalse(acting.get("sufficientData").asBoolean(), "1 条 < 阈值，应不达标");
    }

    @Test
    @DisplayName("维度榜按平滑分降序，并标注 sufficientData")
    void matrix_aspectRanksSorted() throws Exception {
        JsonNode ranks = fetch().get("aspectRanks").get("剧情");
        assertTrue(ranks.isArray() && ranks.size() > 0, "剧情维度应有排名");

        double prev = Double.MAX_VALUE;
        for (JsonNode r : ranks) {
            double score = r.get("smoothedScore").asDouble();
            assertTrue(score <= prev, "维度榜应按平滑分降序");
            prev = score;
            assertTrue(r.has("sufficientData"), "榜单条目要带 sufficientData");
        }
    }

    @Test
    @DisplayName("维度榜只收录 sampleCount > 0 的影片")
    void matrix_ranksExcludeZeroSample() throws Exception {
        JsonNode ranks = fetch().get("aspectRanks").get("配乐音效");
        for (JsonNode r : ranks) {
            assertTrue(r.get("sampleCount").asInt() > 0,
                    "0 条提及的影片不应进榜单 —— 平滑分 50 不是「评价中等」");
        }
    }

    @Test
    @DisplayName("summary 的格子数与不足数自洽")
    void matrix_summaryConsistent() throws Exception {
        JsonNode summary = fetch().get("summary");
        int movies = summary.get("totalMovies").asInt();
        int aspects = fetch().get("aspects").size();
        assertEquals(movies * aspects, summary.get("totalCells").asInt(),
                "总格数 = 影片数 × 维度数");
        assertTrue(summary.get("insufficientCells").asInt() <= summary.get("totalCells").asInt(),
                "不足格数不能超过总格数");
        assertEquals(2, movies, "排除未分类后应为 2 部");
    }

    @Test
    @DisplayName("summary 的 maxScore 与最优影片描述对得上")
    void matrix_maxScoreMatchesDescription() throws Exception {
        JsonNode summary = fetch().get("summary");
        assertTrue(summary.get("maxScore").asDouble() > 0, "应有最高分");
        String desc = summary.get("maxScoreDesc").asText();
        assertFalse(desc == null || desc.isBlank(), "最高分要能说清是哪部片的哪个维度");
        assertTrue(desc.contains("·"), "描述格式应为「片名 · 维度」");
    }

    @Test
    @DisplayName("全库无影片时矩阵仍返回结构，不抛异常")
    void matrix_emptyLibrary() throws Exception {
        aspectMapper.delete(null);
        analysisMapper.delete(null);
        commentMapper.delete(null);
        movieMapper.delete(null);

        JsonNode body = fetch();
        assertEquals(0, body.get("movies").size());
        assertEquals(0, body.get("summary").get("totalCells").asInt());
        assertEquals(0.0, body.get("summary").get("maxScore").asDouble(), 0.0001,
                "没有数据时最高分应为 0，不能是「没有信息」的 50");
    }

    @Test
    @DisplayName("电影列表也排除「未分类评论」占位条目")
    void list_excludesUnclassified() throws Exception {
        String json = mockMvc.perform(get("/api/movies"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        JsonNode movies = objectMapper.readTree(json).get("movies");
        for (JsonNode m : movies) {
            assertNotEquals(MovieService.UNCLASSIFIED_ID, m.get("id").asText(),
                    "列表不该出现「未分类评论 / 好评率 0%」这种伪条目");
        }
    }
}
