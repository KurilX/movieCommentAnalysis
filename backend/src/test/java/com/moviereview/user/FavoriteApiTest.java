package com.moviereview.user;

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

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 「我的收藏」接口测试。
 *
 * 这组断言守的是一件事：**列表必须返回够前端渲染的字段**。
 * 从前 list() 直接返回 Favorite 实体，只有 movieId / userId / createdAt，
 * 前端拿不到片名与海报，「我的收藏」页面就只剩一串 ID ——
 * 接口能通、页面也打开，但没有任何可用信息。这种"能跑但没用"的缺口
 * 不会报错，只会让功能看起来不存在。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class FavoriteApiTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private FavoriteService favoriteService;
    @Autowired private FavoriteMapper favoriteMapper;
    @Autowired private MovieMapper movieMapper;
    @Autowired private CommentMapper commentMapper;
    @Autowired private UserService userService;
    @Autowired private ObjectMapper objectMapper;

    private static final String USER = "favtester";
    private static final String M1 = "Mfav001";
    private static final String M_GONE = "MfavDeleted";

    private Long userId;

    @BeforeEach
    void seed() {
        favoriteMapper.delete(null);
        commentMapper.delete(null);
        movieMapper.delete(null);

        if (userService.findByUsername(USER) == null) {
            userService.register(USER, "pass1234", UserRole.USER);
        }
        userId = userService.findByUsername(USER).getId();

        Movie m = new Movie();
        m.setId(M1);
        m.setTitle("收藏测试片 Movie Title");
        m.setPosterUrl("/posters/" + M1 + ".svg");
        m.setCommentCount(0);
        m.setCreatedAt(LocalDateTime.now());
        movieMapper.insert(m);

        // 好评率用真实星级算：4 条 5 星 + 1 条 2 星 → 4/5 = 0.8
        for (int i = 0; i < 4; i++) insertComment(M1, 5);
        insertComment(M1, 2);
        m.setCommentCount(5);
        movieMapper.updateById(m);
    }

    private void insertComment(String movieId, int rating) {
        CommentEntity c = new CommentEntity();
        c.setMovieId(movieId);
        c.setText("测试评论");
        c.setAuthor("匿名");
        c.setLikeCount(0);
        c.setRating(rating);
        c.setCreatedAt(LocalDateTime.now());
        commentMapper.insert(c);
    }

    private String fetchAsUser() throws Exception {
        return mockMvc.perform(get("/api/favorites")
                        .header("Authorization", "Bearer " + tokenFor()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    }

    private String tokenFor() throws Exception {
        String body = objectMapper.writeValueAsString(
                java.util.Map.of("username", USER, "password", "pass1234"));
        String json = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/auth/login")
                        .contentType("application/json").content(body))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return objectMapper.readTree(json).get("token").asText();
    }

    @Test
    @DisplayName("收藏列表返回片名 / 海报 / 好评率，而不是只有 movieId")
    void list_returnsDisplayFields() throws Exception {
        favoriteService.addFavorite(userId, M1);

        String json = fetchAsUser();
        JsonNode favorites = objectMapper.readTree(json).get("favorites");
        assertEquals(1, favorites.size());

        JsonNode row = favorites.get(0);
        assertEquals(M1, row.get("movieId").asText());
        assertEquals("收藏测试片 Movie Title", row.get("title").asText(),
                "必须带标题 —— 否则页面只剩一串 ID");
        assertEquals("/posters/" + M1 + ".svg", row.get("posterUrl").asText(),
                "必须带海报地址");
        assertEquals(0.8, row.get("positiveRate").asDouble(), 0.0001,
                "好评率应按星级算：4 条 5 星 / 共 5 条");
        assertEquals(5, row.get("commentCount").asInt());
        assertTrue(row.get("available").asBoolean());
        assertNotNull(row.get("createdAt"), "收藏时间必须返回，列表要按它排序");
    }

    @Test
    @DisplayName("count 字段与列表长度一致")
    void list_countMatchesSize() throws Exception {
        favoriteService.addFavorite(userId, M1);
        JsonNode body = objectMapper.readTree(fetchAsUser());
        assertEquals(body.get("favorites").size(), body.get("count").asInt());
    }

    @Test
    @DisplayName("影片被删除后收藏记录仍保留，标记 available=false 而不是整页崩")
    void list_deletedMovieMarkedUnavailable() throws Exception {
        movieMapper.deleteById(M1);

        // 直接插收藏记录（绕过 addFavorite 的存在性假设），模拟「收藏后影片被删」
        favoriteService.addFavorite(userId, M_GONE);

        String json = fetchAsUser();
        JsonNode favorites = objectMapper.readTree(json).get("favorites");
        assertEquals(1, favorites.size(), "影片没了，收藏记录仍应保留");
        JsonNode row = favorites.get(0);
        assertFalse(row.get("available").asBoolean(), "应标记为不可用");
        assertTrue(row.get("title").isNull(), "标题为 null，由前端显示「影片已不存在」");
    }

    @Test
    @DisplayName("空收藏返回空数组而不是 null")
    void list_emptyReturnsEmptyArray() throws Exception {
        JsonNode body = objectMapper.readTree(fetchAsUser());
        assertTrue(body.get("favorites").isArray(), "必须是数组，不能是 null");
        assertEquals(0, body.get("favorites").size());
        assertEquals(0, body.get("count").asInt());
    }

    @Test
    @DisplayName("未登录返回 401")
    void list_unauthenticated() throws Exception {
        mockMvc.perform(get("/api/favorites"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("重复收藏被拒绝")
    void add_duplicateRejected() {
        favoriteService.addFavorite(userId, M1);
        assertThrows(IllegalArgumentException.class,
                () -> favoriteService.addFavorite(userId, M1));
    }
}
