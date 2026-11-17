package com.moviereview.movie;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.moviereview.movie.CommentEntity;
import com.moviereview.movie.CommentMapper;
import com.moviereview.movie.Movie;
import com.moviereview.movie.MovieMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 相似影片与榜单接口测试。
 *
 * <p>相似影片这组断言守的核心是：<b>用中心化余弦而不是普通余弦</b>。
 * 这一条必须有测试 —— 普通余弦在本项目的数据上对任意两部片都返回 0.99+，
 * 排名几乎随机，但接口照样能跑通、页面照样能渲染，
 * 属于"看起来在工作、实际没有信息量"的那类错误。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SimilarAndRankingApiTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private MovieMapper movieMapper;
    @Autowired private CommentMapper commentMapper;
    @Autowired private CommentAnalysisMapper analysisMapper;
    @Autowired private CommentAspectMapper aspectMapper;
    @Autowired private AnalysisService analysisService;
    @Autowired private SimilarMovieService similarService;
    @Autowired private ObjectMapper objectMapper;

    private static final String A = "MsimA";
    private static final String B = "MsimB";
    private static final String C = "MsimC";

    @BeforeEach
    void seed() {
        aspectMapper.delete(null);
        analysisMapper.delete(null);
        commentMapper.delete(null);
        movieMapper.delete(null);

        // 形状设计（这是这组测试的关键，写错了会得到与直觉相反的结论）：
        //
        // 中心化余弦比较的是「各维相对自己均值的偏差」。所以要让 A 与 B 形状相同，
        // 必须让它们**同样的维度偏高、同样的维度偏低**，而不是「都很好看」。
        //
        // A：剧情高 + 配乐低        → 偏差 [+, -, 0, 0, 0]（剧情均值高、配乐均值低）
        // B：剧情高 + 配乐低（整体更差）→ 偏差 [+, -, 0, 0, 0]，与 A 同向
        // C：反之，配乐高 + 剧情低      → 偏差 [-, +, 0, 0, 0]，与 A 反向
        //
        // 踩过的坑：第一版让 A 全为正面、B 全为负面，
        // 结果两边偏差正好相反，相似度算出 -0.864，而断言却期望「高度相似」。
        // 那不是算法错，是测试数据的形状不是我以为的形状。
        insertMovie(A, "形状甲 Alpha");
        insertMovie(B, "形状乙 Beta");
        insertMovie(C, "形状丙 Gamma");

        // A：剧情全正面（偏高）+ 配乐全负面（偏低）
        for (int i = 0; i < 12; i++) insertComment(A, "剧情紧凑精彩好看", 5);
        for (int i = 0; i < 12; i++) insertComment(A, "配乐音效很差难听", 2);

        // B：同形状，整体更差 —— 剧情仍偏高、配乐仍偏低，只是幅度不同
        for (int i = 0; i < 8; i++) insertComment(B, "剧情紧凑精彩好看", 5);
        for (int i = 0; i < 4; i++) insertComment(B, "剧情拖沓难看", 2);
        for (int i = 0; i < 10; i++) insertComment(B, "配乐音效很差难听", 2);

        // C：反向 —— 配乐偏高、剧情偏低
        for (int i = 0; i < 12; i++) insertComment(C, "配乐音效很棒好听", 5);
        for (int i = 0; i < 12; i++) insertComment(C, "剧情拖沓难看", 2);

        refreshCount(A);
        refreshCount(B);
        refreshCount(C);

        // 必须跑预计算，否则 comment_aspect 为空、所有维度 sampleCount=0
        analysisService.rerunAll();
    }

    private void insertMovie(String id, String title) {
        Movie m = new Movie();
        m.setId(id);
        m.setTitle(title);
        m.setCommentCount(0);
        m.setCreatedAt(LocalDateTime.now());
        movieMapper.insert(m);
    }

    private void refreshCount(String movieId) {
        Long cnt = commentMapper.selectCount(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<CommentEntity>()
                        .eq(CommentEntity::getMovieId, movieId));
        Movie m = movieMapper.selectById(movieId);
        if (m != null) {
            m.setCommentCount(cnt == null ? 0 : cnt.intValue());
            movieMapper.updateById(m);
        }
    }

    private void insertComment(String movieId, String text, int rating) {
        CommentEntity c = new CommentEntity();
        c.setMovieId(movieId);
        c.setText(text);
        c.setAuthor("匿名");
        c.setLikeCount(0);
        c.setRating(rating);
        c.setCreatedAt(LocalDateTime.now());
        commentMapper.insert(c);
    }

    // ========== 相似影片 ==========

    @Test
    @DisplayName("相似影片返回结构完整（similar / different / method）")
    void similar_structure() throws Exception {
        mockMvc.perform(get("/api/movies/" + A + "/similar"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.target").exists())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.similar").isArray())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.method").isString());
    }

    @Test
    @DisplayName("相似度必须有区分度 —— 不能所有片都接近 1")
    void similar_hasRealDiscrimination() throws Exception {
        String json = mockMvc.perform(get("/api/movies/" + A + "/similar"))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        JsonNode similar = objectMapper.readTree(json).get("similar");

        assertTrue(similar.size() >= 2, "应有至少两部可比较的影片");

        double max = -2;
        double min = 2;
        for (JsonNode n : similar) {
            double s = n.get("similarity").asDouble();
            max = Math.max(max, s);
            min = Math.min(min, s);
        }
        // 普通余弦在这个数据集上会给 0.999+，跨度接近 0。
        // 中心化余弦至少能拉开明显的差距。
        assertTrue(max - min > 0.05,
                "相似度必须能区分不同影片（实际跨度 " + (max - min)
                        + "）。若接近 0，说明退化成了普通余弦 —— 五维分数都在 40–85 的窄区间，"
                        + "普通余弦对任意两部片都给 0.99+，排名没有意义。");
    }

    @Test
    @DisplayName("形状相同整体高低不同的两部片，应判为高度相似")
    void similar_shapeMatchNotLevelMatch() {
        JsonNode res = objectMapper.valueToTree(
                similarService.findSimilar(A, 5));
        JsonNode similar = res.get("similar");

        // A 与 B 都是「剧情相对偏高、其他维度相对偏低」的形状
        JsonNode bRow = null;
        for (JsonNode n : similar) {
            if (B.equals(n.get("id").asText())) {
                bRow = n;
            }
        }
        assertNotNull(bRow, "B 应出现在相似列表里");
        assertTrue(bRow.get("similarity").asDouble() > 0.5,
                "形状一致的两部片应高度相似，实际：" + bRow.get("similarity").asDouble());
    }

    @Test
    @DisplayName("相似结果附带差异说明与达标维数")
    void similar_carriesExplanation() throws Exception {
        String json = mockMvc.perform(get("/api/movies/" + A + "/similar"))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        JsonNode first = objectMapper.readTree(json).get("similar").get(0);

        assertTrue(first.has("diffs"), "应给出维度差异，否则用户看不出为什么像");
        assertTrue(first.get("diffs").isArray());
        if (first.get("diffs").size() > 0) {
            JsonNode d = first.get("diffs").get(0);
            assertTrue(d.has("aspect") && d.has("gap"), "差异项应含维度名与差值");
        }
        assertTrue(first.has("sufficientDims"), "应标注双方有几维样本达标");
    }

    @Test
    @DisplayName("不存在的影片返回 404")
    void similar_notFound() throws Exception {
        mockMvc.perform(get("/api/movies/Mnotexist/similar"))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("limit 参数生效")
    void similar_respectsLimit() throws Exception {
        String json = mockMvc.perform(get("/api/movies/" + A + "/similar?limit=1"))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(1, objectMapper.readTree(json).get("similar").size());
    }

    // ========== 榜单 ==========

    @Test
    @DisplayName("榜单返回维度榜 + 结构榜，且只含样本达标影片")
    void rankings_structure() throws Exception {
        String json = mockMvc.perform(get("/api/movies/rankings"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        JsonNode body = objectMapper.readTree(json);

        assertTrue(body.has("byAspect"), "应有各维度榜");
        assertTrue(body.has("mostDistinct") && body.has("mostFlat"), "应有分化度榜");
        assertTrue(body.has("wellCovered") && body.has("poorlyCovered"), "应有完备度榜");
        assertTrue(body.has("note"), "应说明为什么不做热度榜");

        // 维度榜里的每一条都必须样本达标
        JsonNode byAspect = body.get("byAspect");
        var it = byAspect.fields();
        while (it.hasNext()) {
            var e = it.next();
            for (JsonNode row : e.getValue().get("best")) {
                assertTrue(row.get("sufficientData").asBoolean(),
                        e.getKey() + " 的榜单里出现了一条样本不足的影片："
                                + row.get("title").asText()
                                + "（n=" + row.get("sampleCount").asInt() + "）");
            }
        }
    }

    @Test
    @DisplayName("分化度 = 五维极差，且榜按它降序")
    void rankings_spreadOrdered() throws Exception {
        JsonNode body = objectMapper.readTree(
                mockMvc.perform(get("/api/movies/rankings"))
                        .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));

        double prev = Double.MAX_VALUE;
        for (JsonNode r : body.get("mostDistinct")) {
            double s = r.get("spread").asDouble();
            assertTrue(s <= prev, "「最有特点」应按分化度降序");
            assertTrue(s >= 0, "分化度不能为负");
            prev = s;
        }
    }

    @Test
    @DisplayName("空库时榜单不崩（返回空数组而非 500）")
    void rankings_emptyLibrary() throws Exception {
        aspectMapper.delete(null);
        analysisMapper.delete(null);
        commentMapper.delete(null);
        movieMapper.delete(null);

        String json = mockMvc.perform(get("/api/movies/rankings"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        JsonNode body = objectMapper.readTree(json);
        assertEquals(0, body.get("mostDistinct").size());
        assertEquals(0, body.get("wellCovered").size());
    }
}
