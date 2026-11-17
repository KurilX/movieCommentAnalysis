package com.moviereview.movie;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 观影建议的判定逻辑。
 *
 * 这些测试守的不是"文案好不好"，而是**结论与数据是否一致**：
 * 好评率 90% 不能给出"不推荐"，样本 3 条不能说"结论稳定"，
 * 没有方面数据不能伪装成"各方面均衡"。
 *
 * 最后一条是实测踩出来的：玩具总动员3 好评率 94%，但六维分数全在 41–52、
 * 一个亮点都点不出来 —— 不是"各方面平庸"，而是影评在谈"感动""经典"，
 * 没出现"剧情""演技"这些锚点词，方面样本只有 12 条。
 * 若当时只说"均衡"，用户会以为分析做完了，实际是我们没看懂这些评论。
 */
class ViewingAdviceServiceTest {

    private final ViewingAdviceService svc = new ViewingAdviceService();

    private Map<String, Integer> dist(int p, int n, int neg) {
        Map<String, Integer> m = new LinkedHashMap<>();
        m.put("positive", p);
        m.put("neutral", n);
        m.put("negative", neg);
        return m;
    }

    private Map<String, Map<String, Object>> aspects(Object[][] spec) {
        Map<String, Map<String, Object>> m = new LinkedHashMap<>();
        for (Object[] row : spec) {
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("sampleCount", row[1]);
            a.put("smoothedScore", ((Number) row[2]).doubleValue());
            m.put((String) row[0], a);
        }
        return m;
    }

    @Test
    @DisplayName("好评率 ≥75% 判推荐")
    void highPositiveRate_recommended() {
        var r = svc.advice(dist(180, 15, 5), Map.of());
        assertEquals("RECOMMENDED", r.get("verdict"));
        assertTrue(String.valueOf(r.get("headline")).contains("94%")
                || String.valueOf(r.get("headline")).contains("90%"));
    }

    @Test
    @DisplayName("好评率 55–75% 且差评多 → 口碑分歧")
    void mixedReputation() {
        var r = svc.advice(dist(120, 20, 60), Map.of());
        assertEquals("MIXED", r.get("verdict"));
    }

    @Test
    @DisplayName("好评率 <55% 判不推荐")
    void lowPositiveRate_notRecommended() {
        var r = svc.advice(dist(80, 40, 80), Map.of());
        assertEquals("NOT_RECOMMENDED", r.get("verdict"));
    }

    @Test
    @DisplayName("样本不足 10 条 → INSUFFICIENT，且可信度为 LOW")
    void tooFewSamples_insufficient() {
        var r = svc.advice(dist(6, 1, 0), Map.of());
        assertEquals("INSUFFICIENT", r.get("verdict"));
        assertEquals("LOW", r.get("confidence"));
        assertTrue(String.valueOf(r.get("headline")).contains("样本太少"));
    }

    @Test
    @DisplayName("评价两极分化时可信度降为 MEDIUM")
    void polarized_mediumConfidence() {
        var r = svc.advice(dist(120, 10, 70), Map.of());
        assertEquals("MEDIUM", r.get("confidence"));
        assertTrue(String.valueOf(r.get("confidenceNote")).contains("分歧"));
    }

    @Test
    @DisplayName("亮点与短板由「与均分差距」判定，不叠加绝对分门槛")
    void highlightsByRelativeGap() {
        // 均分 = (83.9 + 78.4 + 58.8 + 61.5) / 4 ≈ 70.65
        // 演技 83.9 高出 13 → 亮点；配乐 58.8 低 12 → 短板
        var r = svc.advice(dist(170, 28, 2), aspects(new Object[][]{
                {"演技", 52, 83.9},
                {"剧情", 27, 78.4},
                {"画面特效", 7, 58.8},
                {"节奏", 3, 61.5}
        }));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> hi = (List<Map<String, Object>>) r.get("highlights");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> lo = (List<Map<String, Object>>) r.get("weakPoints");

        assertTrue(hi.stream().anyMatch(x -> "演技".equals(x.get("aspect"))),
                "演技应被判为亮点，实际：" + hi);
        assertTrue(lo.stream().anyMatch(x -> "画面特效".equals(x.get("aspect"))),
                "画面特效应被判为短板，实际：" + lo);
    }

    @Test
    @DisplayName("方面样本 <3 条不点名，避免 3 条评论就判死一个维度")
    void tinyAspectSamplesNotNamed() {
        var r = svc.advice(dist(170, 28, 2), aspects(new Object[][]{
                {"演技", 52, 90.0},
                {"配乐音效", 2, 10.0}   // 只有 2 条，分数再极端也不该点名
        }));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> lo = (List<Map<String, Object>>) r.get("weakPoints");
        assertTrue(lo.stream().noneMatch(x -> "配乐音效".equals(x.get("aspect"))),
                "2 条样本不该被点名为短板，实际：" + lo);
    }

    @Test
    @DisplayName("没有方面数据时明确说「没抓到」，不伪装成「各方面均衡」")
    void noAspectData_saysSoInsteadOfBalanced() {
        // 玩具总动员3 的真实情形：好评 94%，但六维合计只有 12 条命中
        var r = svc.advice(dist(187, 12, 1), aspects(new Object[][]{
                {"剧情", 9, 52.6},
                {"演技", 1, 45.5},
                {"画面特效", 2, 46.2}
        }));
        String reasons = String.valueOf(r.get("reasons"));
        // 1 条和 2 条样本的维度会被过滤，剩下剧情 9 条 → 合计 9 < 30
        assertTrue(reasons.contains("命中评论") || reasons.contains("参考价值有限"),
                "应说明方面数据不足，实际：" + reasons);
        assertFalse(reasons.contains("没有明显强项或短板"),
                "样本不足时不能只说均衡，实际：" + reasons);
    }

    @Test
    @DisplayName("零评论时给出 INSUFFICIENT 而不是崩掉")
    void zeroComments_insufficient() {
        var r = svc.advice(dist(0, 0, 0), Map.of());
        assertEquals("INSUFFICIENT", r.get("verdict"));
        assertEquals("NONE", r.get("confidence"));
    }

    @Test
    @DisplayName("所有结论都带数据来源声明")
    void alwaysHasDataSource() {
        var r = svc.advice(dist(180, 15, 5), Map.of());
        assertTrue(String.valueOf(r.get("dataSource")).contains("未使用黑盒推荐算法"));
    }

    @Test
    @DisplayName("强项与短板可以同时为空，此时必须仍有 audience 兜底")
    void highlightsAndWeakPointsCanBothBeEmpty() {
        // 真实数据里「玩具总动员3」与「时空恋旅人」都是 highlights=[] 且 weakPoints=[]：
        // 各维度分数都贴着均分，差距不足以判出强弱。
        //
        // 前端曾经只写了 `v-if="highlights.length || weakPoints.length"` 包住整个区块，
        // 于是这两部片的详情页在结论句下面直接断裂 —— 看起来像渲染失败。
        // 现在前端补了「各维度分数接近」的说明块，但这个断言守的是更根本的一条：
        // **后端必须在 audience 里给出替代信息**，否则前端无从解释。
        var r = svc.advice(dist(200, 12, 1), aspects(new Object[][]{
                {"剧情", 20, 52.0},
                {"演技", 12, 50.5},
                {"画面特效", 11, 51.0},
                {"配乐音效", 15, 49.5},
                {"节奏", 10, 50.0}
        }));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> hi = (List<Map<String, Object>>) r.get("highlights");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> lo = (List<Map<String, Object>>) r.get("weakPoints");
        @SuppressWarnings("unchecked")
        List<String> audience = (List<String>) r.get("audience");

        assertTrue(hi.isEmpty(), "各维贴均分时不该有强项，实际：" + hi);
        assertTrue(lo.isEmpty(), "各维贴均分时不该有短板，实际：" + lo);
        assertFalse(audience.isEmpty(),
                "强弱项都为空时 audience 必须兜底，否则详情页结论区无话可说");
    }

    @Test
    @DisplayName("五个维度都够样本但分数接近时，不误报「数据不足」")
    void flatButSufficient_notReportedAsInsufficient() {
        // 与上一条的区别：这里总样本数跨过 30 条门槛，属于「数据够但确实均衡」，
        // 此时文案应说「均衡」而不是「没抓到」—— 两者对用户的含义完全相反。
        var r = svc.advice(dist(200, 12, 1), aspects(new Object[][]{
                {"剧情", 20, 52.0},
                {"演技", 12, 50.5},
                {"画面特效", 11, 51.0},
                {"配乐音效", 15, 49.5},
                {"节奏", 10, 50.0}
        }));
        String reasons = String.valueOf(r.get("reasons"));
        assertFalse(reasons.contains("参考价值有限"),
                "样本合计 68 条 ≥ 30，不该说样本不足，实际：" + reasons);
        assertTrue(reasons.contains("没有明显强项或短板"),
                "应说明确实均衡，实际：" + reasons);
    }
}
