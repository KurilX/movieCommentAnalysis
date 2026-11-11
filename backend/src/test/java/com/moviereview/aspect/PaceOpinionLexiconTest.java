package com.moviereview.aspect;

import com.moviereview.sentiment.SentimentPolarity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 节奏维度的观点词扩展测试（2026-11-11）。
 *
 * 背景：只靠「节奏」「剪辑」两个锚点，节奏维度覆盖率 2.23%、每部影片中位样本 3 条，
 * 雷达图上这个维度几乎没有信噪比。为此补了 OPINION_LEXICON（观点词 → 方面）。
 *
 * 这里的测试不是"覆盖率够不够"（那是数据统计），而是钉住两条行为边界：
 * 1. 真信号要能捞出来（拖沓/瞌睡/看睡着 这类没有锚点词但明确在讲节奏的表达）
 * 2. 假信号要能被挡住（「什么节奏！！！」「美得想睡觉」这类词面命中但语义无关的）
 *
 * 第 2 条尤其重要：放宽召回最容易赔掉的就是精度，而这些假阳性在雷达图上
 * 表现为"节奏很差"，会让整个方面分析的可信度崩掉。
 */
class PaceOpinionLexiconTest {

    private final RuleBasedAspectAnalyzer analyzer = new RuleBasedAspectAnalyzer();

    private AspectResult pace(String text) {
        Map<String, AspectResult> r = analyzer.analyze(text);
        assertNotNull(r.get("节奏"), "必须始终返回六个维度");
        return r.get("节奏");
    }

    // ========== 真信号：观点词路径应命中 ==========

    @Test
    @DisplayName("「拖沓」无锚点词也能识别为节奏负面")
    void opinion_拖沓_detected() {
        AspectResult r = pace("前半部分其实看着还是不错的，虽然有些拖沓");
        assertTrue(r.mentioned(), "「拖沓」明确在讲节奏，应判为提及");
        assertEquals(SentimentPolarity.NEGATIVE, r.polarity());
        assertTrue(r.triggerWords().contains("拖沓"), "触发词要能说出依据，实际："
                + r.triggerWords());
    }

    @Test
    @DisplayName("「看睡着」识别为节奏负面（影视评论里最典型的节奏差表达）")
    void opinion_看睡着_detected() {
        AspectResult r = pace("前面那么无聊直接把我看睡着了");
        assertTrue(r.mentioned());
        assertEquals(SentimentPolarity.NEGATIVE, r.polarity());
    }

    @Test
    @DisplayName("「太闷」识别为节奏负面")
    void opinion_太闷_detected() {
        AspectResult r = pace("片子还是不错的，就是太闷");
        assertTrue(r.mentioned());
        assertEquals(SentimentPolarity.NEGATIVE, r.polarity());
    }

    @Test
    @DisplayName("「冗长」识别为节奏负面")
    void opinion_冗长_detected() {
        AspectResult r = pace("只能说冗长的铺垫，只为了后面真相的揭示");
        assertTrue(r.mentioned());
        assertEquals(SentimentPolarity.NEGATIVE, r.polarity());
    }

    @Test
    @DisplayName("锚点词命中时不受观点词路径影响（原有行为不变）")
    void anchor_stillWorks() {
        AspectResult r = pace("这部电影的节奏非常好");
        assertTrue(r.mentioned());
        assertTrue(r.triggerWords().contains("节奏"));
    }

    @Test
    @DisplayName("锚点与观点词同时出现时，触发词两者都列出")
    void anchor_and_opinion_bothListed() {
        AspectResult r = pace("节奏略慢，铺垫很长");
        assertTrue(r.mentioned());
        assertTrue(r.triggerWords().contains("节奏"), "实际：" + r.triggerWords());
        assertTrue(r.triggerWords().contains("节奏略慢") || r.triggerWords().contains("慢"),
                "观点词也应列出，实际：" + r.triggerWords());
    }

    // ========== 假信号：必须被挡住 ==========

    @Test
    @DisplayName("「什么节奏！！！」是口语抱怨，不算节奏评价")
    void falsePositive_什么节奏_excluded() {
        // 实测抓到的真误报：评论是「常用标签居然没有李安  什么节奏！！！」
        // 这里的"节奏"是"什么鬼"的口语，与影片节奏无关
        AspectResult r = pace("常用标签居然没有李安  什么节奏！！！");
        assertFalse(r.mentioned(), "「什么节奏」是口语，不该判为在谈影片节奏");
    }

    @Test
    @DisplayName("「美得想睡觉」是夸画面，不算节奏负面")
    void falsePositive_美得想睡_excluded() {
        // 实测抓到的真误报：原评论是「画面确实是好美  美得想哭 美得想睡觉」
        // 这里的"想睡"是形容画面美，不是节奏拖沓
        AspectResult r = pace("画面确实是好美 美得想哭 美得想睡觉");
        assertFalse(r.mentioned(), "「美得想睡觉」在夸画面，不该判成节奏差");
    }

    @Test
    @DisplayName("「太闷」判负面（词典缺「闷」时曾被错判成正面）")
    void polarity_太闷_negative() {
        // 实测发现的真 bug：情感词典里原本没有「闷」，导致「就是太闷」被判 POSITIVE
        // —— 子句无情感信号，L0 按"无信号默认正面"兜底，极性完全反转。
        // 这类洞比覆盖率不足严重得多：覆盖率低只是少显示一个维度，
        // 极性反了会让雷达图显示出错误结论。
        AspectResult r = pace("片子还是不错的，就是太闷");
        assertTrue(r.mentioned());
        assertEquals(SentimentPolarity.NEGATIVE, r.polarity(),
                "「太闷」是负面，不该因为词典缺词被判成正面");
    }

    @Test
    @DisplayName("与节奏无关的负面评论不会误判为节奏（误伤检查）")
    void unrelatedNegative_notDetectedAsPace() {
        AspectResult r = pace("演员演得太差了，完全看不下去");
        assertFalse(r.mentioned(), "这是演技问题，不该算到节奏头上，实际触发词："
                + r.triggerWords());
    }

    @Test
    @DisplayName("其他维度不受观点词扩展影响（只改了节奏）")
    void otherAspects_unaffected() {
        Map<String, AspectResult> r = analyzer.analyze("拍得很美，但没什么意思");
        // 没有视觉锚点词（画面/特效/视觉/摄影/镜头/画质），也不该被"美"这个情感词硬拉进视觉维度
        assertFalse(r.get("画面特效").mentioned(),
                "画面特效只有锚点路径，不该被观点词影响，实际触发词："
                        + r.get("画面特效").triggerWords());
    }
}
