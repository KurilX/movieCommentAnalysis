package com.moviereview.aspect;

import com.moviereview.sentiment.AnalyzerRegistry;
import com.moviereview.sentiment.SentimentPolarity;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * L1 语义方面路径的**端到端**验证（起一个假的 OpenAI 兼容服务，不联网）。
 *
 * ## 这个测试守住的具体事故
 *
 * 修复前：{@code L1LlmAnalyzer} 解析出六维语义判定，但业务路径一律用规则锚定，
 * 于是那些判定**从未被使用**。文档写「L1 的方面级是基于语义的」，
 * 而实际上三套方案的方面识别完全相同 —— 只在单测里成立的结论。
 *
 * 修复后必须能被证明的两件事：
 * 1. 装配层对 L1 返回语义分析器（不是规则）；
 * 2. 对同一句话，语义路径能抓到规则路径**在构造上抓不到**的方面。
 *
 * 第 2 条是关键：只断言"返回了 SemanticAspectAnalyzer 类型"是弱断言 ——
 * 类型对了但内部仍走规则，测试照样绿。所以这里用一句**没有任何锚点词**的
 * 隐式表达做对照：规则必然全未提及，语义必须能给出方面。
 */
class SemanticAspectWiringTest {

    private HttpServer server;
    private String endpoint;

    /** 假模型对任意输入的固定回答：剧情负面，其余未提及。 */
    private static final String MODEL_CONTENT = """
            {"polarity":"NEGATIVE","confidence":0.82,"aspects":{\
            "剧情":"NEGATIVE","演技":"UNMENTIONED","画面特效":"UNMENTIONED",\
            "配乐音效":"UNMENTIONED","节奏":"UNMENTIONED","台词":"UNMENTIONED"}}""";

    @BeforeEach
    void startFakeLlm() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            // 构造一个合法的 OpenAI 协议响应外壳
            String escaped = MODEL_CONTENT
                    .replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
            String body = "{\"choices\":[{\"message\":{\"content\":\"" + escaped + "\"}}]}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
        endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions";
    }

    @AfterEach
    void stopFakeLlm() {
        if (server != null) {
            server.stop(0);
        }
    }

    private AnalyzerRegistry registryWithL1() {
        return new AnalyzerRegistry("L0", "/nonexistent/x.onnx", "/nonexistent/tok", 0.2,
                "sk-test-key", endpoint, "fake-model", 20);
    }

    /** 一句**没有任何方面锚点词**的隐式表达 —— 规则锚定必然一个方面都抓不到。 */
    private static final String IMPLICIT = "看到一半就走了，完全提不起兴趣。";

    @Test
    @DisplayName("L1 可用时，装配层给出语义分析器而不是规则锚定")
    void l1_wiredToSemanticAnalyzer() {
        AnalyzerRegistry registry = registryWithL1();
        assertTrue(registry.llmAvailable());
        assertInstanceOf(SemanticAspectAnalyzer.class, registry.aspectAnalyzer("L1"));
        assertEquals("SEMANTIC", registry.aspectStrategy("L1"));
        // 对照组：L0 仍是规则，两者的差别不能被抹平
        assertInstanceOf(RuleBasedAspectAnalyzer.class, registry.aspectAnalyzer("L0"));
        assertEquals("RULE_ANCHOR", registry.aspectStrategy("L0"));
    }

    @Test
    @DisplayName("关键对照：同一句隐式表达，规则抓不到，语义能抓到")
    void implicitAspect_rulesMiss_semanticCatches() {
        AnalyzerRegistry registry = registryWithL1();

        // 规则路径：这句没有任何锚点词，构造上不可能抓到
        Map<String, AspectResult> rules = registry.aspectAnalyzer("L0").analyze(IMPLICIT);
        assertFalse(rules.get("剧情").mentioned(),
                "规则锚定不该抓到「看到一半就走了」——它没有剧情锚点词。"
                        + "若这里红了，说明锚点表被改宽了，本测试的对照意义需要重新确认");

        // 语义路径：模型说剧情负面，必须真的用上
        Map<String, AspectResult> semantic = registry.aspectAnalyzer("L1").analyze(IMPLICIT);
        AspectResult plot = semantic.get("剧情");
        assertTrue(plot.mentioned(),
                "L1 必须在业务路径上真正使用模型给出的方面判定，否则又退回死代码");
        assertEquals(SentimentPolarity.NEGATIVE, plot.polarity());
    }

    @Test
    @DisplayName("语义路径的未提及维度与规则口径同形（sampleCount=0、无触发词）")
    void semanticPath_sameShapeAsRulePath() {
        AnalyzerRegistry registry = registryWithL1();
        Map<String, AspectResult> semantic = registry.aspectAnalyzer("L1").analyze(IMPLICIT);

        assertEquals(6, semantic.size(), "六维必须齐，否则界面缺行、评测分母错");
        AspectResult music = semantic.get("配乐音效");
        assertFalse(music.mentioned());
        assertEquals(0, music.sampleCount());
        assertTrue(music.triggerWords().isEmpty(), "不拿维度名冒充触发词");
    }

    @Test
    @DisplayName("L1 不可用时回落规则，且策略标识随之变成 RULE_ANCHOR")
    void l1Unavailable_strategyReflectsFallback() {
        AnalyzerRegistry registry = new AnalyzerRegistry("L0", "/nonexistent/x.onnx",
                "/nonexistent/tok", 0.2, "", "", "", 20);
        assertInstanceOf(RuleBasedAspectAnalyzer.class, registry.aspectAnalyzer("L1"));
        assertEquals("RULE_ANCHOR", registry.aspectStrategy("L1"),
                "回落时必须如实报告用的是规则，否则评测报告会把规则结果说成语义结果");
    }
}
