package com.moviereview.feedback;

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

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 观影建议反馈（赞/踩）测试。
 *
 * <p>守四件事：
 * 1. <b>一人一片一票</b>：重复投票走改判，不能累加出两票。
 * 2. <b>样本少不给百分比结论</b>：1 票 100% 一致率没有意义，要标 reliable=false。
 * 3. <b>结论快照</b>：投票时记下当时的 systemVerdict，否则以后重跑分析结论变了，
 *    这条历史投票就对不上号。
 * 4. <b>读公开、写需登录</b>：详情页未登录也要能看到「已有 N 人认同」。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AdviceFeedbackApiTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private AdviceFeedbackMapper fbMapper;
    @Autowired private AdviceFeedbackService fbService;
    @Autowired private MovieMapper movieMapper;
    @Autowired private CommentMapper commentMapper;
    @Autowired private UserService userService;
    @Autowired private ObjectMapper objectMapper;

    private static final String U1 = "fbuser1";
    private static final String U2 = "fbuser2";
    private static final String M = "Mfb001";

    private Long u1Id;
    private Long u2Id;

    @BeforeEach
    void seed() {
        fbMapper.delete(null);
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

        Movie m = new Movie();
        m.setId(M);
        m.setTitle("反馈测试片 Feedback Movie");
        m.setCommentCount(0);
        m.setCreatedAt(LocalDateTime.now());
        movieMapper.insert(m);

        // 足够多的好评，让观影建议给出明确结论（便于验证快照字段）
        for (int i = 0; i < 20; i++) {
            CommentEntity c = new CommentEntity();
            c.setMovieId(M);
            c.setText("剧情紧凑精彩好看");
            c.setAuthor("匿名");
            c.setLikeCount(0);
            c.setRating(5);
            c.setCreatedAt(LocalDateTime.now());
            commentMapper.insert(c);
        }
        Movie upd = movieMapper.selectById(M);
        upd.setCommentCount(20);
        movieMapper.updateById(upd);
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

    private JsonNode json(org.springframework.test.web.servlet.MvcResult r) throws Exception {
        return objectMapper.readTree(r.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    // ========== 投票 ==========

    @Test
    @DisplayName("投票成功并返回统计")
    void vote_works() throws Exception {
        mockMvc.perform(post("/api/feedback/" + M)
                        .header("Authorization", "Bearer " + token(U1))
                        .contentType("application/json")
                        .content("{\"agrees\":true}"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.agreeCount").value(1))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.totalVotes").value(1));
    }

    @Test
    @DisplayName("重复投票是改判，不累加")
    void vote_changeIsUpdateNotInsert() throws Exception {
        String t = token(U1);
        fbService.vote(u1Id, M, true);
        assertEquals(1, fbMapper.selectCount(null).intValue());

        fbService.vote(u1Id, M, false);
        assertEquals(1, fbMapper.selectCount(null).intValue(), "改判不该产生第二条记录");

        JsonNode stats = json(mockMvc.perform(get("/api/feedback/" + M)).andReturn());
        assertEquals(0, stats.get("agreeCount").asInt());
        assertEquals(1, stats.get("disagreeCount").asInt());
        assertEquals(1, stats.get("totalVotes").asInt());
    }

    @Test
    @DisplayName("两个用户各投一票，票数累计")
    void vote_twoUsersAccumulate() throws Exception {
        fbService.vote(u1Id, M, true);
        fbService.vote(u2Id, M, false);

        JsonNode stats = json(mockMvc.perform(get("/api/feedback/" + M)).andReturn());
        assertEquals(2, stats.get("totalVotes").asInt());
        assertEquals(1, stats.get("agreeCount").asInt());
        assertEquals(1, stats.get("disagreeCount").asInt());
        assertEquals(0.5, stats.get("agreementRate").asDouble(), 0.001);
    }

    @Test
    @DisplayName("投票快照当时的系统结论")
    void vote_snapshotsVerdict() {
        fbService.vote(u1Id, M, true);
        AdviceFeedback f = fbMapper.selectList(null).get(0);
        assertNotNull(f.getSystemVerdict(), "必须快照结论，否则重跑分析后历史投票对不上号");
        assertNotEquals("UNKNOWN", f.getSystemVerdict(),
                "本次 seed 的评论足够得出结论，不该是 UNKNOWN");
    }

    @Test
    @DisplayName("样本太少时 reliable=false，不给百分比结论")
    void stats_smallSampleNotReliable() throws Exception {
        fbService.vote(u1Id, M, true);
        JsonNode stats = json(mockMvc.perform(get("/api/feedback/" + M)).andReturn());
        assertEquals(1, stats.get("totalVotes").asInt());
        assertFalse(stats.get("reliable").asBoolean(),
                "1 票 100% 一致率没有意义，必须标不可靠");
        assertTrue(stats.get("note").asText().contains("仅供参考"));
    }

    @Test
    @DisplayName("非法 agrees 值被拒（不做模糊转换）")
    void vote_invalidValueRejected() throws Exception {
        mockMvc.perform(post("/api/feedback/" + M)
                        .header("Authorization", "Bearer " + token(U1))
                        .contentType("application/json")
                        .content("{\"agrees\":\"maybe\"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/feedback/" + M)
                        .header("Authorization", "Bearer " + token(U1))
                        .contentType("application/json")
                        .content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("不存在的影片投票被拒")
    void vote_unknownMovieRejected() throws Exception {
        mockMvc.perform(post("/api/feedback/Mnotexist")
                        .header("Authorization", "Bearer " + token(U1))
                        .contentType("application/json")
                        .content("{\"agrees\":true}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("未登录不能投票（401）")
    void vote_unauthenticated() throws Exception {
        mockMvc.perform(post("/api/feedback/" + M)
                        .contentType("application/json")
                        .content("{\"agrees\":true}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("未登录可以读统计（详情页要能显示已有多少人认同）")
    void stats_publicRead() throws Exception {
        fbService.vote(u1Id, M, true);
        mockMvc.perform(get("/api/feedback/" + M))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.totalVotes").value(1));
    }

    @Test
    @DisplayName("总览按结论分组统计")
    void overview_groupsByVerdict() throws Exception {
        fbService.vote(u1Id, M, true);

        JsonNode body = json(mockMvc.perform(get("/api/feedback/stats/overview"))
                .andExpect(status().isOk()).andReturn());
        assertEquals(1, body.get("totalVotes").asInt());
        assertTrue(body.get("byVerdict").size() >= 1,
                "必须按系统结论分组 —— 只看总体一致率会掩盖「说推荐时准、说不推荐时不准」的结构性偏差");
        assertTrue(body.has("byMovie"), "应能看出用户最不认同哪几部片");
    }

    @Test
    @DisplayName("撤销投票后统计归零")
    void retract_clearsVote() throws Exception {
        String t = token(U1);
        fbService.vote(u1Id, M, true);

        mockMvc.perform(delete("/api/feedback/" + M)
                        .header("Authorization", "Bearer " + t))
                .andExpect(status().isOk());

        JsonNode stats = json(mockMvc.perform(get("/api/feedback/" + M)).andReturn());
        assertEquals(0, stats.get("totalVotes").asInt());
    }
}
