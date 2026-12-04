package com.moviereview.sentiment;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 分析器注册表测试（纯单元，无 Spring）。
 *
 * 测试接缝仍是 {@link SentimentAnalyzer#analyze(String)}，
 * 这里额外验证的是**装配层**的行为：谁能用、不能用时报什么错。
 */
class AnalyzerRegistryTest {

    /** 造一个"什么外部模型都没有"的注册表：这是最严苛的部署环境。 */
    private AnalyzerRegistry bare() {
        return new AnalyzerRegistry("L0", "/nonexistent/sentiment.onnx",
                "/nonexistent/tokenizer", 0.2, "", "", "", 20);
    }

    @Test
    @DisplayName("L0 恒定可用（零外部依赖）")
    void l0_alwaysAvailable() {
        AnalyzerRegistry registry = bare();
        assertTrue(registry.availableKeys().contains(AnalyzerRegistry.L0));
        SentimentAnalyzer l0 = registry.resolve("L0");
        assertEquals("L0-rule", l0.name());
        assertEquals(SentimentPolarity.POSITIVE, l0.analyze("剧情紧凑，演技在线").polarity());
    }

    @Test
    @DisplayName("模型文件不存在时 L2 判为不可用，且 reason 说清楚缺什么")
    void l2_unavailableWhenModelMissing() {
        AnalyzerRegistry registry = bare();
        ModelCapability l2 = registry.capabilityMap().get(AnalyzerRegistry.L2);
        assertFalse(l2.available(), "模型文件不存在时 L2 不该被判为可用");
        assertNotNull(l2.reason(), "不可用必须给出原因，不能只说'不可用'");
        assertTrue(l2.reason().contains("不存在"), "原因要能看出是文件缺失，实际：" + l2.reason());
    }

    @Test
    @DisplayName("未配置 API Key 时 L1 判为未接入")
    void l1_unavailableWithoutApiKey() {
        AnalyzerRegistry registry = bare();
        ModelCapability l1 = registry.capabilityMap().get(AnalyzerRegistry.L1);
        assertFalse(l1.available());
        assertTrue(l1.reason().contains("API Key"), "实际：" + l1.reason());
        assertFalse(registry.llmAvailable());
    }

    @Test
    @DisplayName("解析不可用的同步模型抛 ModelUnavailableException，绝不静默返回 L0")
    void resolve_unavailableL2_throwsInsteadOfFallingBack() {
        AnalyzerRegistry registry = bare();
        ModelUnavailableException e = assertThrows(ModelUnavailableException.class,
                () -> registry.resolve("L2"));
        assertTrue(e.getMessage().contains("L2"));
    }

    @Test
    @DisplayName("解析不认识的模型标识抛 UnknownModelException，并列出支持的名字")
    void resolve_unknownKey_throwsWithSupportedList() {
        AnalyzerRegistry registry = bare();
        UnknownModelException e = assertThrows(UnknownModelException.class,
                () -> registry.resolve("gpt-4"));
        assertTrue(e.getMessage().contains("L0"), "错误信息应列出支持的名字，实际：" + e.getMessage());
        assertTrue(e.getMessage().contains("L2"));
        assertTrue(e.getMessage().contains("L1"));
    }

    @Test
    @DisplayName("不传模型标识时按默认模型解析（前端空值时不该炸）")
    void resolve_blankKey_usesDefault() {
        AnalyzerRegistry registry = bare();
        assertEquals("L0-rule", registry.resolve(null).name());
        assertEquals("L0-rule", registry.resolve("  ").name());
    }

    @Test
    @DisplayName("默认模型可以是 L2，配置被认作 default")
    void defaultKey_canBeL2() {
        AnalyzerRegistry registry = new AnalyzerRegistry("L2", "/nonexistent/x.onnx",
                "/nonexistent/tok", 0.2, "", "", "", 20);
        assertEquals("L2", registry.defaultKey());
        assertTrue(registry.capabilityMap().get(AnalyzerRegistry.L2).isDefault());
        // 但不可用仍不可用 —— 默认标识不改变可用性判定
        assertFalse(registry.capabilityMap().get(AnalyzerRegistry.L2).available());
    }

    @Test
    @DisplayName("非法默认模型标识回落到 L0")
    void defaultKey_illegalFallsBackToL0() {
        AnalyzerRegistry registry = new AnalyzerRegistry("GPT", "/nonexistent/x.onnx",
                "/nonexistent/tok", 0.2, "", "", "", 20);
        assertEquals("L0", registry.defaultKey());
    }

    @Test
    @DisplayName("模型标识大小写不敏感（前端传小写也能用）")
    void resolve_caseInsensitive() {
        AnalyzerRegistry registry = bare();
        assertEquals("L0-rule", registry.resolve("l0").name());
    }

    @Test
    @DisplayName("方面分析器与主分析器同源：L1 未接入时回落 L0 而不是抛异常")
    void aspectAnalyzer_l1Unavailable_fallsBackToL0() {
        AnalyzerRegistry registry = bare();
        // 不抛异常，且能真的分析出方面
        var aspects = registry.aspectAnalyzer("L1").analyze("画面很美但是剧情很烂");
        assertNotNull(aspects.get("剧情"));
        assertEquals(SentimentPolarity.NEGATIVE, aspects.get("剧情").polarity());
        // 回落时策略必须报 RULE_ANCHOR —— 否则评测报告会把规则结果说成语义结果
        assertEquals("RULE_ANCHOR", registry.aspectStrategy("L1"));
    }

    @Test
    @DisplayName("L0/L2 的方面识别走规则锚点，策略标识为 RULE_ANCHOR")
    void aspectStrategy_l0l2_isRuleAnchor() {
        AnalyzerRegistry registry = bare();
        assertEquals("RULE_ANCHOR", registry.aspectStrategy("L0"));
        assertEquals("RULE_ANCHOR", registry.aspectStrategy("L2"));
        assertTrue(registry.aspectAnalyzer("L0")
                instanceof com.moviereview.aspect.RuleBasedAspectAnalyzer);
    }

    @Test
    @DisplayName("L1 可用时方面识别走语义判定（不再用规则锚定顶替）")
    void aspectAnalyzer_l1Available_usesSemanticPath() {
        // 配了完整的 L1 三项才算接入；这里不会真的发请求，只验证装配结果
        AnalyzerRegistry registry = new AnalyzerRegistry("L0", "/nonexistent/x.onnx",
                "/nonexistent/tok", 0.2, "sk-test-key",
                "http://127.0.0.1:1/v1/chat/completions", "deepseek-v4.1-flash", 20);
        assertTrue(registry.llmAvailable(), "三项齐全时 L1 应判为可用");

        assertTrue(registry.aspectAnalyzer("L1")
                        instanceof com.moviereview.aspect.SemanticAspectAnalyzer,
                "L1 可用时必须走语义方面判定 —— 否则模型解析出的六维结果永远进不了业务路径");
        assertEquals("SEMANTIC", registry.aspectStrategy("L1"));
    }

    @Test
    @DisplayName("能力列表覆盖全部三个模型，顺序稳定")
    void capabilities_coversAllThree() {
        AnalyzerRegistry registry = bare();
        var caps = registry.capabilities();
        assertEquals(3, caps.size());
        assertEquals(AnalyzerRegistry.L0, caps.get(0).key());
        assertEquals(AnalyzerRegistry.L2, caps.get(1).key());
        assertEquals(AnalyzerRegistry.L1, caps.get(2).key());
        assertNull(caps.get(0).reason(), "可用的模型不该有不可用原因");
    }

    @Test
    @DisplayName("模型路径为相对路径时不抛异常（路径解析不该炸启动）")
    void l2_relativePathDoesNotThrow() {
        assertDoesNotThrow(() -> new AnalyzerRegistry("L0",
                Path.of("ml/models/sentiment.onnx").toString(),
                Path.of("ml/models/tokenizer").toString(), 0.2, "", "", "", 20));
    }

    @Test
    @DisplayName("L1 配了 Key 但缺 endpoint 或 model 时判不可用，而不是初始化成功再崩")
    void l1_missingEndpointOrModel_isUnavailable() {
        // 只有 Key 没有 endpoint —— 半个配置不该被当成可用
        AnalyzerRegistry noEndpoint = new AnalyzerRegistry("L0", "/x.onnx", "/tok", 0.2,
                "sk-test-key", "", "deepseek-v4.1-flash", 20);
        assertFalse(noEndpoint.capabilityMap().get(AnalyzerRegistry.L1).available());
        assertTrue(noEndpoint.capabilityMap().get(AnalyzerRegistry.L1).reason()
                .contains("endpoint"), "原因应指出缺 endpoint");

        // 只有 Key 和 endpoint 没有 model
        AnalyzerRegistry noModel = new AnalyzerRegistry("L0", "/x.onnx", "/tok", 0.2,
                "sk-test-key", "http://127.0.0.1:1/v1/chat/completions", "", 20);
        assertFalse(noModel.capabilityMap().get(AnalyzerRegistry.L1).available());
        assertTrue(noModel.capabilityMap().get(AnalyzerRegistry.L1).reason()
                .contains("模型名"), "原因应指出缺模型名");
    }
}
