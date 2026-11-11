package com.moviereview.evaluation;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.*;

/**
 * AI 标注解析的归一化行为测试。
 *
 * 这些用例全部来自实测中真实发生的模型输出，不是假想的：
 * - 模型用 NOT_MENTIONED 而不是 UNMENTIONED
 * - 模型在 implicitAspects 里写中文词（导演风格/作者性）
 * - 模型在 reason 里用未转义的半角引号导致整个 JSON 坏掉
 *
 * 为什么要专门测这几条：它们都是「模型没按 prompt 来」的情况。
 * 如果代码只是静默兜底，错误会无声通过 —— 标注文件看起来完整，
 * 但内容已经不是模型本意了。复核的人根本发现不了。
 */
class AiAnnotationParsingTest {

    /** 用反射调私有方法：这些是纯函数，不值得为它们把 API 开出去。 */
    private Object invoke(String method, Class<?>[] types, Object... args) throws Exception {
        Method m = AiAnnotationService.class.getDeclaredMethod(method, types);
        m.setAccessible(true);
        AiAnnotationService svc = new AiAnnotationService(
                null, "k", "http://x", "m", 20);
        return m.invoke(svc, args);
    }

    private String normalizeAspect(String raw) throws Exception {
        return (String) invoke("normalizeAspect", new Class<?>[]{String.class}, raw);
    }

    private String normalizePolarity(String raw) throws Exception {
        return (String) invoke("normalizePolarity", new Class<?>[]{String.class}, raw);
    }

    @Test
    @DisplayName("NOT_MENTIONED 归一化为 UNMENTIONED（模型实际这么写过）")
    void aspect_notMentioned() throws Exception {
        assertEquals("UNMENTIONED", normalizeAspect("NOT_MENTIONED"));
        assertEquals("UNMENTIONED", normalizeAspect("not_mentioned"));
        assertEquals("UNMENTIONED", normalizeAspect("NOT MENTIONED"));
    }

    @Test
    @DisplayName("标准三分类原样保留")
    void aspect_standardValues() throws Exception {
        assertEquals("POSITIVE", normalizeAspect("POSITIVE"));
        assertEquals("NEUTRAL", normalizeAspect("neutral"));
        assertEquals("NEGATIVE", normalizeAspect("Negative"));
        assertEquals("UNMENTIONED", normalizeAspect("UNMENTIONED"));
    }

    @Test
    @DisplayName("规范外的方面值按未提及处理，但不会崩")
    void aspect_unknownValue() throws Exception {
        // 模型偶尔给 GOOD/BAD 这类词。归为未提及是保守选择，
        // 至少不会把"没表态"错报成"表态了"
        assertEquals("UNMENTIONED", normalizeAspect("GOOD"));
        assertEquals("UNMENTIONED", normalizeAspect(""));
    }

    @Test
    @DisplayName("极性：标准三类原样保留")
    void polarity_standard() throws Exception {
        assertEquals("POSITIVE", normalizePolarity("POSITIVE"));
        assertEquals("NEUTRAL", normalizePolarity("neutral"));
        assertEquals("NEGATIVE", normalizePolarity("NEGATIVE"));
    }

    @Test
    @DisplayName("极性：模型明确说 UNSURE 时保留（这是合理的输出）")
    void polarity_explicitUnsure() throws Exception {
        assertEquals("UNSURE", normalizePolarity("UNSURE"));
        assertEquals("UNSURE", normalizePolarity("uncertain"));
    }

    @Test
    @DisplayName("极性：空值抛异常，绝不静默变成 UNSURE")
    void polarity_blank_throws() {
        // 这是实测踩过的坑：解析失败的整行被兜底成 UNSURE，
        // 看起来像"AI 说不好判断"，实际是代码没读懂。
        // 复核的人会因此误判模型能力。
        assertThrows(Exception.class, () -> normalizePolarity(""));
        assertThrows(Exception.class, () -> normalizePolarity(null));
    }

    @Test
    @DisplayName("JSON 修复：reason 里未转义的双引号能被救回来")
    void repairJson_unescapedQuotesInReason() throws Exception {
        // 真实失败原文（ann-0005 那次）
        String broken = "{\"docPolarity\":\"NEUTRAL\","
                + "\"reason\":\"属中性描述；\"话唠\"\"血腥\"分别暗示台词与画面\"}";
        String repaired = (String) invoke("repairJson", new Class<?>[]{String.class}, broken);

        // 修完之后必须是合法 JSON
        var node = new com.fasterxml.jackson.databind.ObjectMapper().readTree(repaired);
        assertEquals("NEUTRAL", node.path("docPolarity").asText());
        assertTrue(node.path("reason").asText().contains("话唠"),
                "reason 内容应保留，实际：" + node.path("reason").asText());
    }

    @Test
    @DisplayName("JSON 修复：没有 reason 字段时明确失败，不无限修复")
    void repairJson_noReasonField_throws() {
        assertThrows(Exception.class, () ->
                invoke("repairJson", new Class<?>[]{String.class}, "{\"a\":\"b\""));
    }
}
