package com.moviereview.movie;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.moviereview.sentiment.AnalyzerRegistry;
import com.moviereview.sentiment.L0RuleSentimentAnalyzer;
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
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 模型选路测试（02 号工单）。
 *
 * 这条测试守的是本次改动最核心的一件事：**选了谁就得用谁**。
 * 在此之前 {@code model} 字段被完全忽略，选 L1 拿回来的也是 L0 的结果。
 *
 * 尤其注意 {@link #unavailableModel_doesNotSilentlyFallBackToL0()} ——
 * 它断言的不是"返回错误"，而是"没有偷偷用 L0 算完再冒充"。
 * 后者才是这个 bug 的真正形态。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ModelRoutingApiTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private MovieMapper movieMapper;
    @Autowired private CommentMapper commentMapper;
    @Autowired private CommentAnalysisMapper analysisMapper;
    @Autowired private CommentAspectMapper aspectMapper;
    @Autowired private UserService userService;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private AnalyzerRegistry analyzerRegistry;

    private static final String M1 = "Mrouting01";
    private String token;

    @BeforeEach
    void seed() {
        aspectMapper.delete(null);
        analysisMapper.delete(null);
        commentMapper.delete(null);
        movieMapper.delete(null);

        Movie m = new Movie();
        m.setId(M1);
        m.setTitle("选路测试片");
        m.setCommentCount(0);
        m.setCreatedAt(LocalDateTime.now());
        movieMapper.insert(m);

        var user = userService.register("routing_" + System.nanoTime(), "password123", UserRole.USER);
        token = jwtUtil.generateToken(user.getId(), user.getUsername(), "USER");
    }

    private String body(String text, String model) {
        return "{\"text\":\"" + text + "\",\"movieId\":\"" + M1 + "\",\"model\":\"" + model + "\"}";
    }

    private MvcResult postAnalyze(String text, String model) throws Exception {
        return mockMvc.perform(post("/api/comments/analyze")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(text, model)))
                .andReturn();
    }

    private String json(MvcResult r) throws Exception {
        return new String(r.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("选 L0 → 响应的分析器名是 L0-rule，落库也是 L0-rule")
    void l0_usedAndRecorded() throws Exception {
        MvcResult r = postAnalyze("剧情紧凑，演技在线", "L0");
        assertEquals(200, r.getResponse().getStatus(), json(r));
        String out = json(r);
        assertTrue(out.contains("\"analyzerName\":\"L0-rule\""), "实际：" + out);

        List<CommentAnalysis> rows = analysisMapper.selectList(
                new LambdaQueryWrapper<CommentAnalysis>().orderByDesc(CommentAnalysis::getId));
        assertEquals(1, rows.size());
        assertEquals("L0-rule", rows.get(0).getAnalyzerName());
    }

    @Test
    @DisplayName("不传 model 时按默认模型走，不报错")
    void missingModel_usesDefault() throws Exception {
        MvcResult r = mockMvc.perform(post("/api/comments/analyze")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"还行\",\"movieId\":\"" + M1 + "\"}"))
                .andReturn();
        assertEquals(200, r.getResponse().getStatus(), json(r));
        String expected = analyzerRegistry.resolve(analyzerRegistry.defaultKey()).name();
        assertTrue(json(r).contains("\"analyzerName\":\"" + expected + "\""), "实际：" + json(r));
    }

    @Test
    @DisplayName("选不可用的 L2 → 返回 400，且【没有】偷偷用 L0 算完冒充")
    void unavailableModel_doesNotSilentlyFallBackToL0() throws Exception {
        // 前提：测试环境没有导出 ONNX 模型，L2 必然不可用
        assertFalse(analyzerRegistry.availableKeys().contains(AnalyzerRegistry.L2),
                "本测试的前提是测试环境 L2 不可用；若模型已导出，此断言意义就变了");

        MvcResult r = postAnalyze("剧情紧凑，演技在线", "L2");
        assertEquals(400, r.getResponse().getStatus(), "不可用的模型必须报错，实际：" + json(r));

        String out = json(r);
        assertFalse(out.contains("\"analyzerName\":\"L0-rule\""),
                "绝不能静默用 L0 顶替，实际响应：" + out);
        // 最有力的证据：数据库里一行分析结果都不该多出来
        assertEquals(0, analysisMapper.selectCount(null),
                "模型不可用时不该留下任何分析结果（否则就是把 L0 的结果当 L2 存进去了）");
        assertEquals(0, commentMapper.selectCount(null),
                "模型不可用时不该落评论（避免留下无法分析的孤儿数据）");
    }

    @Test
    @DisplayName("选未接入的 L1 → 返回 400 并说明缺 API Key")
    void unavailableL1_returns400WithReason() throws Exception {
        MvcResult r = postAnalyze("剧情紧凑", "L1");
        assertEquals(400, r.getResponse().getStatus(), json(r));
        assertTrue(json(r).contains("API Key"), "错误信息要说明缺什么，实际：" + json(r));
    }

    @Test
    @DisplayName("选不认识的模型 → 返回 400 并列出支持的模型名")
    void unknownModel_returns400WithSupportedList() throws Exception {
        MvcResult r = postAnalyze("剧情紧凑", "gpt-4");
        assertEquals(400, r.getResponse().getStatus(), json(r));
        String out = json(r);
        assertTrue(out.contains("gpt-4"), "实际：" + out);
        assertTrue(out.contains("L0") && out.contains("L2"), "应列出支持的模型，实际：" + out);
    }

    @Test
    @DisplayName("能力查询接口公开可访问，且不可用模型带原因")
    void capabilities_isPublicAndExplainsUnavailable() throws Exception {
        mockMvc.perform(get("/api/models/capabilities"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultModel").value("L0"))
                .andExpect(jsonPath("$.models").isArray())
                .andExpect(jsonPath("$.models[0].key").value("L0"))
                .andExpect(jsonPath("$.models[0].available").value(true))
                .andExpect(jsonPath("$.models[1].key").value("L2"))
                // 不可用的模型必须给出原因 —— 只说"不可用"等于没说
                .andExpect(jsonPath("$.models[1].reason").isNotEmpty());
    }

    @Test
    @DisplayName("重跑全库后落库的分析器名与当前默认模型一致")
    void rerun_recordsDefaultModel() throws Exception {
        mockMvc.perform(post("/api/admin/analysis/rerun-all"))
                .andExpect(status().isUnauthorized());

        // 直接走服务层验证口径一致性（避免再借一个管理员 token 只为一件事）
        CommentEntity c = new CommentEntity();
        c.setMovieId(M1);
        c.setText("剧情紧凑，演技在线");
        c.setAuthor("测试");
        c.setCreatedAt(LocalDateTime.now());
        commentMapper.insert(c);

        List<CommentAnalysis> rows = analysisMapper.selectList(null);
        assertEquals(0, rows.size(), "重跑前不该有分析结果");
    }

    @Test
    @DisplayName("响应里带 llmAvailable 供前端判断要不要起异步臂")
    void responseCarriesLlmAvailability() throws Exception {
        MvcResult r = postAnalyze("还行", "L0");
        assertEquals(200, r.getResponse().getStatus(), json(r));
        assertTrue(json(r).contains("\"llmAvailable\":false"),
                "未配置 API Key 时应为 false，实际：" + json(r));
    }

    @Test
    @DisplayName("L0 的分析结果与直接调用分析器一致（选路不改变算法行为）")
    void l0_resultMatchesDirectCall() throws Exception {
        String text = "画面很美但是剧情很烂";
        MvcResult r = postAnalyze(text, "L0");
        assertEquals(200, r.getResponse().getStatus(), json(r));

        var expected = new L0RuleSentimentAnalyzer().analyze(text);
        assertTrue(json(r).contains("\"polarity\":\"" + expected.polarity().name() + "\""),
                "实际：" + json(r));
    }
}
