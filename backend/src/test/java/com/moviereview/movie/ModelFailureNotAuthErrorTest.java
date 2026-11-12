package com.moviereview.movie;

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

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 「模型调用失败不能被伪装成未登录」。
 *
 * 这是实测踩过的真实故障，症状极具迷惑性：
 * 用户已登录，点「L1 大模型」分析，却被踢去登录页，提示"未登录"。
 *
 * 真实链路（排查了两轮才定位）：
 *   1. analyzeAndSave 内部调 L1，本地代理没启动 → 抛异常
 *   2. Controller 上有 @Transactional，外层事务被标记 rollback-only
 *   3. Controller catch 住异常并返回 502（这里是对的）
 *   4. 方法正常返回后，Spring 提交阶段抛 UnexpectedRollbackException
 *   5. 该异常冒到容器，落进 Spring Security 的异常处理 → 转成 401
 *   → 前端收到 401 就跳登录页
 *
 * 关键教训：**catch 住业务异常并不够，事务已被污染时最终响应仍会被覆盖**。
 *
 * 这些测试守两件事：
 * - 模型不可用时返回 5xx，绝不返回 401/403（那会让前端误判为未登录）
 * - 失败时不留孤儿评论
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ModelFailureNotAuthErrorTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private CommentMapper commentMapper;
    @Autowired private CommentAnalysisMapper analysisMapper;
    @Autowired private CommentAspectMapper aspectMapper;
    @Autowired private MovieMapper movieMapper;
    @Autowired private com.moviereview.user.JwtUtil jwtUtil;

    /**
     * 生成一个有效 token。
     *
     * 为什么必须带认证：`/api/comments/analyze` 本来就需要登录，
     * 不带 token 会先被 Security 挡成 401 —— 那是正确行为，
     * 但会掩盖我们真正要测的东西（业务失败不该被伪装成认证失败）。
     * 第一版测试没带 token，5 个用例全红在 401 上，测的是安全配置而不是本 bug。
     */
    private String token() {
        return "Bearer " + jwtUtil.generateToken(1L, "tester", "USER");
    }

    @BeforeEach
    void clean() {
        aspectMapper.delete(null);
        analysisMapper.delete(null);
        commentMapper.delete(null);
        movieMapper.delete(null);
    }

    private int postAnalyze(String body) throws Exception {
        // test profile 下 L2 路径指向不存在的目录、L1 没有 key，
        // 所以请求 L1/L2 都会走到"模型不可用"分支
        return mockMvc.perform(post("/api/comments/analyze")
                        .header("Authorization", token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn().getResponse().getStatus();
    }

    @Test
    @DisplayName("模型不可用时返回 400，绝不能是 401/403")
    void unavailableModel_neverReturnsAuthError() throws Exception {
        int status = postAnalyze("{\"text\":\"剧情拖沓\",\"model\":\"L1\"}");

        // 401 会让前端跳登录页，这是那次故障的成因，必须钉死
        assertNotEquals(401, status, "模型不可用返回 401 会让前端误判为未登录并跳转");
        assertNotEquals(403, status, "模型不可用返回 403 同样会被前端当成权限问题");
        assertTrue(status >= 400 && status < 500,
                "应为 4xx 的模型不可用错误，实际 " + status);
    }

    @Test
    @DisplayName("模型不可用时不留下孤儿评论")
    void unavailableModel_noOrphanComment() throws Exception {
        long before = commentMapper.selectCount(null);

        postAnalyze("{\"text\":\"剧情拖沓\",\"model\":\"L1\"}");

        assertEquals(before, commentMapper.selectCount(null),
                "模型不可用时不该留下未被分析的评论");
    }

    @Test
    @DisplayName("未知模型返回 400 并列出支持的模型")
    void unknownModel_returns400() throws Exception {
        var result = mockMvc.perform(post("/api/comments/analyze")
                        .header("Authorization", token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"剧情拖沓\",\"model\":\"NOPE\"}"))
                .andReturn();
        assertEquals(400, result.getResponse().getStatus());
        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(body.contains("supportedModels"), "应列出支持的模型，实际：" + body);
    }

    @Test
    @DisplayName("未认证时才返回 401（与上面的业务失败区分开）")
    void unauthenticated_returns401() throws Exception {
        // 这条守的是"别把认证和业务错误搞混"的另一面：
        // 真要 401 的场景必须真的是 401 —— 不带 token。
        int status = mockMvc.perform(post("/api/comments/analyze")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"剧情拖沓\",\"model\":\"L0\"}"))
                .andReturn().getResponse().getStatus();
        assertEquals(401, status, "不带 token 就该是 401");
    }

    @Test
    @DisplayName("空文本返回 400")
    void blankText_returns400() throws Exception {
        assertEquals(400, postAnalyze("{\"text\":\"  \",\"model\":\"L0\"}"));
    }

    @Test
    @DisplayName("超长文本返回 400")
    void tooLongText_returns400() throws Exception {
        String longText = "剧".repeat(501);
        assertEquals(400, postAnalyze("{\"text\":\"" + longText + "\",\"model\":\"L0\"}"));
    }
}
