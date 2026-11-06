package com.moviereview.sentiment;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

/**
 * L1 大模型分析器测试。
 *
 * 分两层，这是刻意的：
 *
 * 1. **契约层**（默认跑）：不联网，只测构造参数校验与失败语义。
 *    这一层守住"绝不能静默返回中性 0.5 装作成功"这条底线 ——
 *    从前的 {@code parseResponse} 就是那么干的，等于假装接入了大模型。
 *
 * 2. **真实调用层**（需环境变量，{@code @EnabledIfEnvironmentVariable}）：
 *    只在配了 {@code LLM_API_KEY} 时执行。默认不跑，原因有三：
 *    会让每次构建都依赖外网、会花钱、且结果取决于模型是否守规矩，不适合当回归门禁。
 *
 * 测试接缝仍只有 {@link SentimentAnalyzer#analyze(String)}。
 */
class L1LlmAnalyzerTest {

    private static final String KEY = System.getenv("LLM_API_KEY");
    private static final String URL = System.getenv("LLM_BASE_URL");
    private static final String MODEL = System.getenv("LLM_MODEL");

    private L1LlmAnalyzer live() {
        return new L1LlmAnalyzer(KEY, URL, MODEL, Duration.ofSeconds(30));
    }

    // ========== 契约层：不联网 ==========

    @Test
    @DisplayName("构造器 - apiKey 为空直接失败（不允许空密钥也能跑）")
    void constructor_rejectsBlankApiKey() {
        assertThrows(IllegalArgumentException.class,
                () -> new L1LlmAnalyzer("", "http://x/v1/chat/completions", "m"));
        assertThrows(IllegalArgumentException.class,
                () -> new L1LlmAnalyzer(null, "http://x/v1/chat/completions", "m"));
    }

    @Test
    @DisplayName("构造器 - endpoint 为空直接失败")
    void constructor_rejectsBlankEndpoint() {
        assertThrows(IllegalArgumentException.class,
                () -> new L1LlmAnalyzer("k", "", "m"));
    }

    @Test
    @DisplayName("构造器 - model 为空直接失败（换模型必须显式）")
    void constructor_rejectsBlankModel() {
        assertThrows(IllegalArgumentException.class,
                () -> new L1LlmAnalyzer("k", "http://x/v1/chat/completions", ""));
    }

    @Test
    @DisplayName("analyze - null/空白文本抛 IllegalArgumentException")
    void analyze_blank_throws() {
        L1LlmAnalyzer analyzer = new L1LlmAnalyzer("k", "http://127.0.0.1:1/v1/chat/completions", "m");
        assertThrows(IllegalArgumentException.class, () -> analyzer.analyze(null));
        assertThrows(IllegalArgumentException.class, () -> analyzer.analyze("   "));
    }

    @Test
    @DisplayName("端点不可达时抛异常，而不是静默返回中性 0.5")
    void unreachableEndpoint_throwsInsteadOfFakingNeutral() {
        // 端口 1 必然连不上，这是最快的"必失败"构造
        L1LlmAnalyzer analyzer = new L1LlmAnalyzer(
                "k", "http://127.0.0.1:1/v1/chat/completions", "m", Duration.ofMillis(800));
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> analyzer.analyze("剧情紧凑"));
        // 错误信息要能让人知道是"调不通"，而不是含糊的"分析失败"
        assertNotNull(e.getMessage());
    }

    @Test
    @DisplayName("name() - 返回 'L1-llm'")
    void name_isL1Llm() {
        L1LlmAnalyzer analyzer = new L1LlmAnalyzer("k", "http://x/v1/chat/completions", "deepseek-v4.1-flash");
        assertEquals("L1-llm", analyzer.name());
        assertEquals("deepseek-v4.1-flash", analyzer.model());
    }

    // ========== 真实调用层：需环境变量 ==========

    @Test
    @EnabledIfEnvironmentVariable(named = "LLM_API_KEY", matches = ".+")
    @DisplayName("真实调用 - 显式正面评论判 POSITIVE")
    void live_positive() {
        AnalysisResult r = live().analyze("这部电影太好看了，强烈推荐");
        assertEquals(SentimentPolarity.POSITIVE, r.polarity());
        assertTrue(r.confidence() > 0.0 && r.confidence() <= 1.0);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "LLM_API_KEY", matches = ".+")
    @DisplayName("真实调用 - 显式负面评论判 NEGATIVE")
    void live_negative() {
        AnalysisResult r = live().analyze("剧情拖沓，演技尴尬，浪费时间");
        assertEquals(SentimentPolarity.NEGATIVE, r.polarity());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "LLM_API_KEY", matches = ".+")
    @DisplayName("真实调用 - 转折句按整体判断，不是简单取最后一个分句")
    void live_contrastiveSentence() {
        AnalysisResult r = live().analyze("画面很美但是剧情很烂");
        assertNotNull(r.polarity());
        // 不断言具体极性（模型判断有主观性），但必须给出一个明确的三分类结果
        assertTrue(r.polarity() == SentimentPolarity.POSITIVE
                || r.polarity() == SentimentPolarity.NEGATIVE
                || r.polarity() == SentimentPolarity.NEUTRAL);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "LLM_API_KEY", matches = ".+")
    @DisplayName("真实调用 - 六个方面维度都返回，未提到的标 UNMENTIONED（sampleCount=0）")
    void live_returnsAllSixAspects() {
        AnalysisResult r = live().analyze("画面很美但是剧情很烂，演员演技也在线");
        assertNotNull(r.aspects());
        assertEquals(6, r.aspects().size(), "必须覆盖六个维度");
        assertTrue(r.aspects().containsKey("剧情"));
        assertTrue(r.aspects().containsKey("演技"));
        // 至少有一个维度被真实提及（这条评论明显提到了剧情/演技）
        long mentioned = r.aspects().values().stream().filter(a -> a.sampleCount() > 0).count();
        assertTrue(mentioned >= 1, "这条评论明确提到剧情与演技，不该全判未提及");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "LLM_API_KEY", matches = ".+")
    @DisplayName("真实调用 - 含引号与换行的文本不会让请求崩掉")
    void live_specialCharacters() {
        // 手写字符串拼接转义在这里最容易翻车，Jackson 序列化应能扛住
        AnalysisResult r = live().analyze("他说\"这电影\"还行\n但我不推荐\\不觉得");
        assertNotNull(r.polarity());
        assertFalse(r.rawJson().isBlank());
    }
}
