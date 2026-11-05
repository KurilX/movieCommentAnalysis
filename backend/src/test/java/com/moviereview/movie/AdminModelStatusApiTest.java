package com.moviereview.movie;

import com.moviereview.user.JwtUtil;
import com.moviereview.user.UserRole;
import com.moviereview.user.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 后台模型状态接口测试（06 号工单）。
 *
 * 守两件事：权限边界不破（匿名必须 401），
 * 以及"全库结果是谁算的"这个数字真的能被读出来。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AdminModelStatusApiTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private MovieMapper movieMapper;
    @Autowired private CommentMapper commentMapper;
    @Autowired private CommentAnalysisMapper analysisMapper;
    @Autowired private CommentAspectMapper aspectMapper;
    @Autowired private UserService userService;
    @Autowired private JwtUtil jwtUtil;

    private static final String M1 = "Mstatus01";
    private String adminToken;

    @BeforeEach
    void seed() {
        aspectMapper.delete(null);
        analysisMapper.delete(null);
        commentMapper.delete(null);
        movieMapper.delete(null);

        Movie m = new Movie();
        m.setId(M1);
        m.setTitle("模型状态测试片");
        m.setCommentCount(0);
        m.setCreatedAt(LocalDateTime.now());
        movieMapper.insert(m);

        var admin = userService.register("status_admin_" + System.nanoTime(), "password123", UserRole.ADMIN);
        adminToken = jwtUtil.generateToken(admin.getId(), admin.getUsername(), "ADMIN");
    }

    @Test
    @DisplayName("匿名访问模型状态返回 401")
    void capabilities_unauthenticated_returns401() throws Exception {
        mockMvc.perform(get("/api/admin/model/capabilities"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("管理员可读到三个模型的状态与不可用原因")
    void capabilities_returnsModelStates() throws Exception {
        mockMvc.perform(get("/api/admin/model/capabilities")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultModel").value("L0"))
                .andExpect(jsonPath("$.models.length()").value(3))
                .andExpect(jsonPath("$.models[0].key").value("L0"))
                .andExpect(jsonPath("$.models[0].available").value(true))
                .andExpect(jsonPath("$.models[1].key").value("L2"))
                .andExpect(jsonPath("$.models[1].reason").isNotEmpty());
    }

    @Test
    @DisplayName("库为空时 analyzedBy 为 null，而不是报错或空串")
    void capabilities_emptyDb_analyzedByIsNull() throws Exception {
        mockMvc.perform(get("/api/admin/model/capabilities")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.analyzedBy").doesNotExist());
    }

    @Test
    @DisplayName("提交一条评论后，analyzedBy 报出实际使用的分析器名")
    void capabilities_reflectsRecordedAnalyzer() throws Exception {
        var user = userService.register("status_user_" + System.nanoTime(), "password123", UserRole.USER);
        String userToken = jwtUtil.generateToken(user.getId(), user.getUsername(), "USER");

        mockMvc.perform(post("/api/comments/analyze")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"剧情紧凑，演技在线\",\"movieId\":\"" + M1 + "\",\"model\":\"L0\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/admin/model/capabilities")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.analyzedBy").value("L0-rule"));
    }

    @Test
    @DisplayName("普通用户访问后台模型状态返回 403（权限边界不放宽）")
    void capabilities_asNormalUser_returns403() throws Exception {
        var user = userService.register("status_normal_" + System.nanoTime(), "password123", UserRole.USER);
        String token = jwtUtil.generateToken(user.getId(), user.getUsername(), "USER");

        mockMvc.perform(get("/api/admin/model/capabilities")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
    }
}
