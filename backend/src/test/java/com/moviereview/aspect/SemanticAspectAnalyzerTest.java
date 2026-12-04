package com.moviereview.aspect;

import com.moviereview.sentiment.AnalysisResult;
import com.moviereview.sentiment.SentimentAnalyzer;
import com.moviereview.sentiment.SentimentPolarity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 语义方面分析器测试。
 *
 * 这个类存在的原因是一个**只在单测里成立的功能**：L1 早就解析了六维语义判定，
 * 但业务路径一律用规则锚定，于是「L1 的方面级是基于语义的」在生产环境从未发生。
 * 下面的测试守住三件事，任何一件被改坏都会让那个窟窿重新出现：
 *
 * 1. 模型说 UNMENTIONED 就是未提及（sampleCount=0），与规则口径同形；
 * 2. 六维全返回，未提及的也要在（否则界面会缺行、评测会算错分母）；
 * 3. 能从已有的分析结果里取方面，不重复调模型（L1 重复调用就是翻倍的钱和时间）。
 */
class SemanticAspectAnalyzerTest {

    /** 造一个返回固定结果的假分析器，并记录被调用次数。 */
    private static class FakeAnalyzer implements SentimentAnalyzer {
        final AtomicInteger calls = new AtomicInteger();
        private final AnalysisResult result;

        FakeAnalyzer(AnalysisResult result) {
            this.result = result;
        }

        @Override
        public AnalysisResult analyze(String text) {
            calls.incrementAndGet();
            return result;
        }

        @Override
        public String name() {
            return "fake-llm";
        }
    }

    private AnalysisResult result(Map<String, AnalysisResult.AspectScore> aspects) {
        return new AnalysisResult(SentimentPolarity.NEGATIVE, 0.8, List.of(), aspects, "{}");
    }

    private Map<String, AnalysisResult.AspectScore> fullAspects() {
        Map<String, AnalysisResult.AspectScore> m = new LinkedHashMap<>();
        // 一条典型的转折句：剧情负面、演技正面，其余未提及
        m.put("剧情", new AnalysisResult.AspectScore(SentimentPolarity.NEGATIVE, 0.8, 1));
        m.put("演技", new AnalysisResult.AspectScore(SentimentPolarity.POSITIVE, 0.8, 1));
        for (String k : List.of("画面特效", "配乐音效", "节奏", "台词")) {
            m.put(k, new AnalysisResult.AspectScore(SentimentPolarity.NEUTRAL, 0.0, 0));
        }
        return m;
    }

    @Test
    @DisplayName("UNMENTIONED 映射为未提及：mentioned=false、置信度 0、无触发词")
    void unmentioned_mapsToNotMentioned() {
        var analyzer = new SemanticAspectAnalyzer(new FakeAnalyzer(result(fullAspects())));
        Map<String, AspectResult> out = analyzer.analyze("画面很美但是剧情很烂，演技在线");

        AspectResult plot = out.get("剧情");
        assertTrue(plot.mentioned());
        assertEquals(SentimentPolarity.NEGATIVE, plot.polarity());
        assertEquals(1, plot.sampleCount());

        AspectResult dialogue = out.get("台词");
        assertFalse(dialogue.mentioned(), "模型判 UNMENTIONED 的维度不能算提及");
        assertEquals(0, dialogue.sampleCount());
        assertEquals(0.0, dialogue.confidence(), 1e-9);
    }

    @Test
    @DisplayName("模型没给的维度也要返回（六维齐全，否则界面缺行、评测分母错）")
    void returnsAllSixEvenIfModelOmitsThem() {
        Map<String, AnalysisResult.AspectScore> partial = new LinkedHashMap<>();
        partial.put("剧情", new AnalysisResult.AspectScore(SentimentPolarity.POSITIVE, 0.9, 1));
        var analyzer = new SemanticAspectAnalyzer(new FakeAnalyzer(result(partial)));

        Map<String, AspectResult> out = analyzer.analyze("剧情不错");
        assertEquals(6, out.size(), "六个维度必须全部返回，实际：" + out.keySet());
        assertEquals(SemanticAspectAnalyzer.ASPECT_NAMES, List.copyOf(out.keySet()),
                "顺序要与规则口径一致，界面按此顺序展示");
        assertFalse(out.get("配乐音效").mentioned());
    }

    @Test
    @DisplayName("analyze() 每次调用模型一次，结果直接取自模型输出")
    void analyze_callsModelOnce() {
        FakeAnalyzer fake = new FakeAnalyzer(result(fullAspects()));
        var analyzer = new SemanticAspectAnalyzer(fake);
        analyzer.analyze("剧情很烂");
        assertEquals(1, fake.calls.get());
    }

    @Test
    @DisplayName("fromResult() 不再调用模型（L1 复用同一次分析，避免翻倍开销）")
    void fromResult_doesNotCallModel() {
        FakeAnalyzer fake = new FakeAnalyzer(result(fullAspects()));
        var analyzer = new SemanticAspectAnalyzer(fake);

        Map<String, AspectResult> out = analyzer.fromResult(result(fullAspects()));

        assertEquals(0, fake.calls.get(),
                "已经有 AnalysisResult 时不该再调一次模型 —— L1 单条 2.4 秒，全库重跑就是翻倍");
        assertEquals(SentimentPolarity.NEGATIVE, out.get("剧情").polarity());
        assertFalse(out.get("节奏").mentioned());
    }

    @Test
    @DisplayName("触发词留空，不拿维度名冒充（否则界面上是「触发词：剧情」的自证循环）")
    void triggerWordsStayEmpty() {
        var analyzer = new SemanticAspectAnalyzer(new FakeAnalyzer(result(fullAspects())));
        Map<String, AspectResult> out = analyzer.analyze("剧情很烂");

        assertTrue(out.get("剧情").triggerWords().isEmpty(),
                "模型输出里没有「命中哪个词」的信息，填维度名会变成自证循环");
    }

    @Test
    @DisplayName("aspects 为 null 时全部按未提及处理，不抛异常")
    void nullAspects_treatedAsUnmentioned() {
        var analyzer = new SemanticAspectAnalyzer(new FakeAnalyzer(result(null)));
        Map<String, AspectResult> out = analyzer.analyze("随便一句");

        assertEquals(6, out.size());
        assertTrue(out.values().stream().noneMatch(AspectResult::mentioned));
    }

    @Test
    @DisplayName("aggregate：只统计被提及的维度，未提及不进分母")
    void aggregate_countsOnlyMentioned() {
        var analyzer = new SemanticAspectAnalyzer(new FakeAnalyzer(result(fullAspects())));
        Map<String, AspectAggregate> agg = analyzer.aggregate(List.of("a", "b", "c"));

        assertEquals(3, agg.get("剧情").mentionedCount());
        assertEquals(0, agg.get("台词").mentionedCount(), "未提及的维度样本数为 0");
        assertEquals(0.0, agg.get("台词").rawScore(), 1e-9);
    }

    @Test
    @DisplayName("构造器拒绝 null 分析器")
    void constructor_rejectsNull() {
        assertThrows(IllegalArgumentException.class, () -> new SemanticAspectAnalyzer(null));
    }
}
