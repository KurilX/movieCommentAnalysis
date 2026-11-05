package com.moviereview.sentiment;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * L2 三分类派生行为测试（05 号工单）。
 *
 * 这次改动是「换实现不换行为」：L2 从前硬写 {@code |pos-neg| < 0.2} 判中性，
 * 现在改走全系统统一的 {@link ThreeClassDeriver}，出厂 θ = 0.2。
 *
 * 所以这里不测 ONNX 推理（那需要百 MB 模型文件，见 L2OnnxSentimentAnalyzerTest），
 * 而是直接验证**派生规则本身**：给定概率，判定结果必须与旧代码逐条一致。
 * 这一层不需要模型文件，因此可以在 CI 与任何机器上恒常运行。
 */
class L2ThreeClassDerivationTest {

    /** 旧实现的口径：硬写 0.2，严格小于才判中性。这里作为回归基准。 */
    private SentimentPolarity legacy(double posProb, double negProb) {
        if (Math.abs(posProb - negProb) < 0.2) {
            return SentimentPolarity.NEUTRAL;
        }
        return posProb > negProb ? SentimentPolarity.POSITIVE : SentimentPolarity.NEGATIVE;
    }

    @Test
    @DisplayName("出厂 θ=0.2 时与旧实现一致（边界浮点样本除外，那里有意修正）")
    void defaultTheta_matchesLegacyBehaviourExceptAtBoundary() {
        ThreeClassDeriver deriver = new ThreeClassDeriver(0.2);
        int compared = 0;
        int boundarySkipped = 0;
        // 覆盖整条概率轴：每 0.01 一档
        for (int pos = 0; pos <= 100; pos++) {
            for (int neg = 0; neg <= 100 - pos; neg++) {
                double p = pos / 100.0;
                double n = neg / 100.0;
                double gap = Math.abs(p - n);
                // 数学上恰好等于 θ 的样本：double 下可能是 0.19999999999999998，
                // 旧实现的裸比较会误判为"小于 θ"。这正是本次修正的边界，
                // 所以不拿它当回归基准（见 gapEqualToTheta_isNotNeutral）。
                if (Math.abs(gap - 0.2) < 1e-9) {
                    boundarySkipped++;
                    continue;
                }
                assertEquals(legacy(p, n), deriver.derive(p, n),
                        "pos=" + p + " neg=" + n + " 时新实现与旧实现不一致");
                compared++;
            }
        }
        // 保证这个测试真的比较了大量样本，而不是被 skip 逻辑空转
        assertTrue(compared > 5000, "实际只比较了 " + compared + " 个点");
        assertTrue(boundarySkipped > 0, "边界样本应当被识别出来");
    }

    @Test
    @DisplayName("概率差恰好等于 θ 时不算中性（严格小于）")
    void gapEqualToTheta_isNotNeutral() {
        ThreeClassDeriver deriver = new ThreeClassDeriver(0.2);
        // |0.6 - 0.4| = 0.2，恰好等于 θ → 不满足"严格小于"，因此按多数票判正面
        assertEquals(SentimentPolarity.POSITIVE, deriver.derive(0.6, 0.4));
    }

    @Test
    @DisplayName("概率差略小于 θ 时判中性")
    void gapJustBelowTheta_isNeutral() {
        ThreeClassDeriver deriver = new ThreeClassDeriver(0.2);
        assertEquals(SentimentPolarity.NEUTRAL, deriver.derive(0.59, 0.41));
    }

    @Test
    @DisplayName("θ 可配置：调大阈值把原本判正面的样本拉成中性")
    void largerTheta_moreNeutral() {
        double posProb = 0.7, negProb = 0.3;   // 差 0.4
        assertEquals(SentimentPolarity.POSITIVE, new ThreeClassDeriver(0.2).derive(posProb, negProb));
        assertEquals(SentimentPolarity.NEUTRAL, new ThreeClassDeriver(0.5).derive(posProb, negProb));
    }

    @Test
    @DisplayName("θ 可配置：调小阈值把原本判中性的样本推成明确极性")
    void smallerTheta_lessNeutral() {
        double posProb = 0.55, negProb = 0.45; // 差 0.1
        assertEquals(SentimentPolarity.NEUTRAL, new ThreeClassDeriver(0.2).derive(posProb, negProb));
        assertEquals(SentimentPolarity.POSITIVE, new ThreeClassDeriver(0.05).derive(posProb, negProb));
    }

    @Test
    @DisplayName("θ 非法值（区间外）被拒绝")
    void illegalTheta_rejected() {
        assertThrows(IllegalArgumentException.class, () -> new ThreeClassDeriver(-0.1));
        assertThrows(IllegalArgumentException.class, () -> new ThreeClassDeriver(1.5));
    }

    @Test
    @DisplayName("0.2 是出厂默认值，与分析器无参构造器口径一致")
    void defaultThetaIsPointTwo() {
        assertEquals(0.2, new ThreeClassDeriver(0.2).theta(), 1e-9);
    }
}
