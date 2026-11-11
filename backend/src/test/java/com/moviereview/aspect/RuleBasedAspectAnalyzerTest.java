package com.moviereview.aspect;

import com.moviereview.sentiment.L0RuleSentimentAnalyzer;
import com.moviereview.sentiment.SentimentPolarity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 规则方面级分析器测试。
 *
 * spec 创新点 2：六维方面级情感分析。
 * spec 红线：转折句必须切分、锚点显式才报告。
 */
class RuleBasedAspectAnalyzerTest {

    private final AspectAnalyzer analyzer = new RuleBasedAspectAnalyzer(new L0RuleSentimentAnalyzer());

    @Test
    @DisplayName("aspectNames - 返回六维")
    void aspectNames_returnsSixDimensions() {
        assertEquals(6, analyzer.aspectNames().size());
        assertTrue(analyzer.aspectNames().contains("剧情"));
        assertTrue(analyzer.aspectNames().contains("演技"));
    }

    @Test
    @DisplayName("转折句切分：'画面很美但是剧情很烂' → 画面=POSITIVE, 剧情=NEGATIVE")
    void contrastiveSentence_splitsClauses() {
        Map<String, AspectResult> results = analyzer.analyze("画面很美但是剧情很烂");
        AspectResult visuals = results.get("画面特效");
        AspectResult plot = results.get("剧情");

        assertTrue(visuals.mentioned(), "画面应被提及");
        assertEquals(SentimentPolarity.POSITIVE, visuals.polarity(),
                "画面应为正面（'美'）");

        assertTrue(plot.mentioned(), "剧情应被提及");
        assertEquals(SentimentPolarity.NEGATIVE, plot.polarity(),
                "剧情应为负面（'烂'）");
    }

    @Test
    @DisplayName("观点词也能报告方面：'太拖沓了' 报告节奏（2026-11-11 行为变更）")
    void opinionWord_reportsAspect() {
        // ⚠️ 行为变更：原断言是「拖沓是观点词，不报告任何方面」。
        //
        // 2026-11-11 改为：观点词可以报告方面，但只对覆盖率不足的维度开放，
        // 且要过"排除语境"这道闸（「什么节奏」「美得想睡觉」仍被挡住）。
        //
        // 变更理由（实测 4000 条）：只靠 节奏/剪辑 两个锚点，覆盖率 2.23%，
        // 每部影片中位样本 3 条、20 部里仅 3 部达 10 条 —— 雷达图上这个维度
        // 没有信噪比可言。补观点词后覆盖率 3.63%、达 10 条的影片 7 部。
        //
        // 原设计「只认锚点」是为了保精度，但代价是这个维度形同虚设。
        // 现在的取舍：对低覆盖维度开一条窄路，用排除语境控制误报。
        Map<String, AspectResult> results = analyzer.analyze("太拖沓了");
        assertTrue(results.get("节奏").mentioned(),
                "「拖沓」明确在讲节奏，应报告节奏维度");
        assertEquals(SentimentPolarity.NEGATIVE, results.get("节奏").polarity());

        // 但这个词不该连带污染其他维度
        assertFalse(results.get("剧情").mentioned(), "「拖沓」不该让剧情被提及");
        assertFalse(results.get("演技").mentioned(), "「拖沓」不该让演技被提及");
    }

    @Test
    @DisplayName("锚点显式才报告：'剧情拖沓' 报告剧情（'剧情'是锚点词）")
    void explicitAnchor_reported() {
        Map<String, AspectResult> results = analyzer.analyze("剧情拖沓");
        assertTrue(results.get("剧情").mentioned(), "'剧情' 是锚点词，应报告剧情");
    }

    @Test
    @DisplayName("未提及的方面 sampleCount=0")
    void unmentionedAspects_zeroSampleCount() {
        Map<String, AspectResult> results = analyzer.analyze("演技在线");
        AspectResult plot = results.get("剧情");
        assertFalse(plot.mentioned(), "剧情未提及");
        assertEquals(0, plot.sampleCount());
    }

    @Test
    @DisplayName("多方面同句：'剧情紧凑演技在线' → 剧情=POSITIVE, 演技=POSITIVE")
    void multipleAspectsInOneClause() {
        Map<String, AspectResult> results = analyzer.analyze("剧情紧凑演技在线");
        assertEquals(SentimentPolarity.POSITIVE, results.get("剧情").polarity());
        assertEquals(SentimentPolarity.POSITIVE, results.get("演技").polarity());
    }

    @Test
    @DisplayName("null text 抛 IllegalArgumentException")
    void nullText_throws() {
        assertThrows(IllegalArgumentException.class, () -> analyzer.analyze(null));
    }

    @Test
    @DisplayName("aggregate - 贝叶斯平滑小样本向 50 收缩")
    void aggregate_bayesianSmoothing() {
        // 1 条正面评论
        Map<String, AspectAggregate> aggs = analyzer.aggregate(List.of("演技在线"));
        AspectAggregate acting = aggs.get("演技");
        assertEquals(1, acting.mentionedCount());
        // 原始分数应为 100（1/1 正面）
        assertEquals(100.0, acting.rawScore(), 1e-9);
        // 平滑后应 < 100（向 50 收缩）
        assertTrue(acting.smoothedScore() < 100.0, "小样本应向 50 收缩");
        assertTrue(acting.smoothedScore() > 50.0, "平滑后应高于 50（有正面证据）");
        // 样本量 < 10 → sufficientData=false
        assertFalse(acting.sufficientData(), "样本量 < 10 应为 insufficient");
    }

    @Test
    @DisplayName("aggregate - 大样本平滑效果减弱")
    void aggregate_largeSampleLessSmoothing() {
        // 100 条正面评论
        List<String> texts = new java.util.ArrayList<>();
        for (int i = 0; i < 100; i++) {
            texts.add("演技在线");
        }
        Map<String, AspectAggregate> aggs = analyzer.aggregate(texts);
        AspectAggregate acting = aggs.get("演技");
        assertEquals(100, acting.mentionedCount());
        assertTrue(acting.sufficientData(), "样本量 ≥ 10 应为 sufficient");
        // 平滑后应接近 100（100 条全正面，先验影响小）
        assertTrue(acting.smoothedScore() > 90.0, "大样本平滑后应接近 100");
    }

    @Test
    @DisplayName("aggregate - 空列表抛 IllegalArgumentException")
    void aggregate_empty_throws() {
        assertThrows(IllegalArgumentException.class, () -> analyzer.aggregate(List.of()));
    }
}
