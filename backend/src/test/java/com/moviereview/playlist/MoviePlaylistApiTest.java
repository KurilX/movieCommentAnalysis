package com.moviereview.playlist;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.moviereview.movie.CommentEntity;
import com.moviereview.movie.CommentMapper;
import com.moviereview.movie.Movie;
import com.moviereview.movie.MovieMapper;
import com.moviereview.user.UserRole;
import com.moviereview.user.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 片单接口测试。
 *
 * 守三件事：
 * 1. <b>归属隔离</b>：A 用户看不到也改不了 B 用户的片单，且统一回 404 不是 403
 *    （403 等于告诉探测者「这个 id 存在」）。
 * 2. <b>集合分析正确</b>：每部片的维度数据要真的组装出来，不能因为片单里有
 *    多部片就只返回第一部。
 * 3. <b>校验有效</b>：重复添加、不存在的影片、空片单名都要被拒。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MoviePlaylistApiTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private MoviePlaylistService playlistService;
    @Autowired private MoviePlaylistMapper playlistMapper;
    @Autowired private MoviePlaylistItemMapper itemMapper;
    @Autowired private MovieMapper movieMapper;
    @Autowired private CommentMapper commentMapper;
    @Autowired private UserService userService;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private com.moviereview.movie.AnalysisService analysisService;
    @Autowired private com.moviereview.movie.CommentAnalysisMapper analysisMapper;
    @Autowired private com.moviereview.movie.CommentAspectMapper aspectMapper;

    private static final String U1 = "pluser1";
    private static final String U2 = "pluser2";
    private static final String M1 = "Mpl001";
    private static final String M2 = "Mpl002";

    private Long u1Id;
    private Long u2Id;

    @BeforeEach
    void seed() {
        itemMapper.delete(null);
        playlistMapper.delete(null);
        aspectMapper.delete(null);
        analysisMapper.delete(null);
        commentMapper.delete(null);
        movieMapper.delete(null);

        if (userService.findByUsername(U1) == null) {
            userService.register(U1, "pass1234", UserRole.USER);
        }
        if (userService.findByUsername(U2) == null) {
            userService.register(U2, "pass1234", UserRole.USER);
        }
        u1Id = userService.findByUsername(U1).getId();
        u2Id = userService.findByUsername(U2).getId();

        insertMovie(M1, "片单一号 Matched Movie");
        insertMovie(M2, "片单二号 Second Movie");
        // M1: 12 条剧情（9 正 3 负）→ 达标；M2: 2 条演技 → 不达标
        for (int i = 0; i < 9; i++) {
            insertComment(M1, "剧情紧凑精彩", 5);
        }
        for (int i = 0; i < 3; i++) {
            insertComment(M1, "剧情拖沓难看", 2);
        }
        insertComment(M2, "演技在线", 5);
        insertComment(M2, "演技尴尬", 1);

        // 评论插完再回填计数
        refreshCommentCount(M1);
        refreshCommentCount(M2);

        // ⚠️ 必须跑预计算：片单的集合分析读的是 comment_aspect 表，
        // 只插 comment 而不跑 rerunAll()，所有维度的 sampleCount 都会是 0 ——
        // 断言会以「期望 12 实际 0」的形式失败，看起来像查询写错了，
        // 实际是根本没生成方面级结果。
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

    /** 评论插完之后回填 commentCount —— 插影片时评论还不存在，那时算会得到 0。 */
    private void refreshCommentCount(String movieId) {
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

    private String token(String username) throws Exception {
        String body = objectMapper.writeValueAsString(
                java.util.Map.of("username", username, "password", "pass1234"));
        String json = mockMvc.perform(post("/api/auth/login")
                        .contentType("application/json").content(body))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readTree(json).get("token").asText();
    }

    private JsonNode json(MvcResult r) throws Exception {
        return objectMapper.readTree(r.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    // ========== CRUD ==========

    @Test
    @DisplayName("创建片单并出现在列表里")
    void create_andList() throws Exception {
        String t = token(U1);
        mockMvc.perform(post("/api/playlists")
                        .header("Authorization", "Bearer " + t)
                        .contentType("application/json")
                        .content("{\"name\":\"我的片单\",\"description\":\"测试用\"}"))
                .andExpect(status().isOk());

        JsonNode body = json(mockMvc.perform(get("/api/playlists")
                .header("Authorization", "Bearer " + t)).andReturn());
        assertEquals(1, body.get("count").asInt());
        assertEquals("我的片单", body.get("playlists").get(0).get("name").asText());
        assertEquals(0, body.get("playlists").get(0).get("itemCount").asInt());
    }

    @Test
    @DisplayName("空片单名被拒绝")
    void create_blankNameRejected() throws Exception {
        mockMvc.perform(post("/api/playlists")
                        .header("Authorization", "Bearer " + token(U1))
                        .contentType("application/json")
                        .content("{\"name\":\"   \"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("未登录返回 401")
    void list_unauthenticated() throws Exception {
        mockMvc.perform(get("/api/playlists")).andExpect(status().isUnauthorized());
    }

    // ========== 归属隔离 ==========

    @Test
    @DisplayName("看不到他人的片单（列表只返回自己的）")
    void list_isolatedBetweenUsers() throws Exception {
        playlistService.create(u1Id, "U1 的片单", null);
        playlistService.create(u2Id, "U2 的片单", null);

        JsonNode u1List = json(mockMvc.perform(get("/api/playlists")
                .header("Authorization", "Bearer " + token(U1))).andReturn());
        assertEquals(1, u1List.get("count").asInt());
        assertEquals("U1 的片单", u1List.get("playlists").get(0).get("name").asText());
    }

    @Test
    @DisplayName("访问他人片单返回 404（不是 403，避免泄露 id 是否存在）")
    void detail_otherUserGets404() throws Exception {
        Long p = playlistService.create(u1Id, "私有片单", null)
                .get("id") instanceof Integer i ? i.longValue() : 0L;

        mockMvc.perform(get("/api/playlists/" + p)
                        .header("Authorization", "Bearer " + token(U2)))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("改他人片单返回 404")
    void update_otherUserGets404() throws Exception {
        Object idObj = playlistService.create(u1Id, "私有片单", null).get("id");
        long p = ((Number) idObj).longValue();

        mockMvc.perform(put("/api/playlists/" + p)
                        .header("Authorization", "Bearer " + token(U2))
                        .contentType("application/json")
                        .content("{\"name\":\"改名\"}"))
                .andExpect(status().isNotFound());
    }

    // ========== 条目 ==========

    @Test
    @DisplayName("加影片、计数正确、重复添加被拒")
    void addItem_andDuplicateRejected() throws Exception {
        String t = token(U1);
        long pid = ((Number) playlistService.create(u1Id, "片单", null).get("id")).longValue();

        mockMvc.perform(post("/api/playlists/" + pid + "/items")
                        .header("Authorization", "Bearer " + t)
                        .contentType("application/json")
                        .content("{\"movieId\":\"" + M1 + "\"}"))
                .andExpect(status().isOk());

        JsonNode body = json(mockMvc.perform(get("/api/playlists")
                .header("Authorization", "Bearer " + t)).andReturn());
        assertEquals(1, body.get("playlists").get(0).get("itemCount").asInt());

        // 重复
        mockMvc.perform(post("/api/playlists/" + pid + "/items")
                        .header("Authorization", "Bearer " + t)
                        .contentType("application/json")
                        .content("{\"movieId\":\"" + M1 + "\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("加不存在的影片被拒")
    void addItem_unknownMovieRejected() throws Exception {
        long pid = ((Number) playlistService.create(u1Id, "片单", null).get("id")).longValue();
        mockMvc.perform(post("/api/playlists/" + pid + "/items")
                        .header("Authorization", "Bearer " + token(U1))
                        .contentType("application/json")
                        .content("{\"movieId\":\"Mnope\"}"))
                .andExpect(status().isBadRequest());
    }

    // ========== 集合分析 ==========

    @Test
    @DisplayName("详情返回每部片的五维数据，且汇总统计自洽")
    void detail_assemblesAllMovies() throws Exception {
        String t = token(U1);
        long pid = ((Number) playlistService.create(u1Id, "对比片单", null).get("id")).longValue();
        playlistService.addItem(u1Id, pid, M1);
        playlistService.addItem(u1Id, pid, M2);

        JsonNode body = json(mockMvc.perform(get("/api/playlists/" + pid)
                .header("Authorization", "Bearer " + t)).andReturn());

        JsonNode movies = body.get("movies");
        assertEquals(2, movies.size(), "两部片都要返回，不能只返回第一部");

        // 每部片都要有自己的维度数据（不是同一份复制）
        JsonNode m1 = movies.get(0);
        JsonNode m2 = movies.get(1);
        assertTrue(m1.has("aspects") && m2.has("aspects"));

        JsonNode m1Plot = m1.get("aspects").get("剧情");
        assertEquals(12, m1Plot.get("sampleCount").asInt(), "M1 剧情应有 12 条提及");
        assertTrue(m1Plot.get("sufficientData").asBoolean(), "12 条 ≥ 阈值");

        JsonNode m2Acting = m2.get("aspects").get("演技");
        assertEquals(2, m2Acting.get("sampleCount").asInt(), "M2 演技应有 2 条提及");
        assertFalse(m2Acting.get("sufficientData").asBoolean(), "2 条 < 阈值，应仅参照");

        // 汇总：2 部 × 5 维 = 10 格
        JsonNode sum = body.get("summary");
        assertEquals(2, sum.get("movieCount").asInt());
        assertEquals(10, sum.get("totalCells").asInt(), "总格数 = 影片数 × 维度数");
        assertTrue(sum.has("dimAvg"), "应给出各维度在片单内的均分");
        assertTrue(sum.has("strongestDim"), "应给出最强维度");
        assertTrue(sum.has("weakestDim"), "应给出最弱维度");
    }

    @Test
    @DisplayName("空片单的汇总不崩（除零保护）")
    void detail_emptyPlaylist() throws Exception {
        String t = token(U1);
        long pid = ((Number) playlistService.create(u1Id, "空片单", null).get("id")).longValue();

        JsonNode body = json(mockMvc.perform(get("/api/playlists/" + pid)
                .header("Authorization", "Bearer " + t)).andReturn());
        assertEquals(0, body.get("movies").size());
        assertEquals(0, body.get("summary").get("totalCells").asInt());
        // 没有片时 avgPositiveRate 必须是 0 而不是 NaN（前端 toFixed 会把 NaN 显示成 "NaN"）
        assertFalse(Double.isNaN(body.get("summary").get("avgPositiveRate").asDouble()));
    }

    @Test
    @DisplayName("影片被删后条目仍保留并标记 available=false")
    void detail_deletedMovieMarkedUnavailable() throws Exception {
        String t = token(U1);
        long pid = ((Number) playlistService.create(u1Id, "片单", null).get("id")).longValue();
        playlistService.addItem(u1Id, pid, M1);
        movieMapper.deleteById(M1);

        JsonNode body = json(mockMvc.perform(get("/api/playlists/" + pid)
                .header("Authorization", "Bearer " + t)).andReturn());
        JsonNode m = body.get("movies").get(0);
        assertFalse(m.get("available").asBoolean(), "影片没了仍要保留条目并标不可用");
        assertTrue(m.get("title").isNull());
    }

    @Test
    @DisplayName("删除片单会连带清掉条目，不留孤儿行")
    void delete_cascadesItems() throws Exception {
        String t = token(U1);
        long pid = ((Number) playlistService.create(u1Id, "待删片单", null).get("id")).longValue();
        playlistService.addItem(u1Id, pid, M1);
        assertEquals(1, itemMapper.selectCount(null).intValue());

        mockMvc.perform(delete("/api/playlists/" + pid)
                        .header("Authorization", "Bearer " + t))
                .andExpect(status().isOk());

        assertEquals(0, itemMapper.selectCount(null).intValue(),
                "片单删了，条目不能残留");
    }
}
