package com.moviereview.evaluation;

import com.moviereview.sentiment.AnalyzerRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 方面级评测的过滤与口径测试。
 *
 * 这里测的不是"模型准不准"（那需要真实标注集，属实验），
 * 而是**评测逻辑本身可不可信**：
 * - 低参考价值样本（quality=low）必须被排除
 * - 未复核的草稿（reviewed=false）必须被拒绝
 * - 两种口径（strict / withUnmentioned）算出来的东西不一样
 * - 样本量不足时必须标 reliable=false
 *
 * 为什么这些比"模型准不准"更重要：评测逻辑错了，得出的所有数字都是错的，
 * 而且看起来一切正常 —— 这是最难发现的一类错。
 */
class AspectEvaluationTest {

    private AnalyzerRegistry registry() {
        // 只用 L0：不依赖模型文件，任何机器都能跑
        return new AnalyzerRegistry("L0", "/nonexistent/x.onnx", "/nonexistent/tok",
                0.2, "", "", "", 20);
    }

    private Path writeCsv(Path dir, String body) throws Exception {
        Path p = dir.resolve("annotation.csv");
        String header = "id,text,doc_polarity,plot,acting,visual,music,pace,dialogue,"
                + "implicit_aspects,reason,source,reviewed,quality,quality_note\n";
        Files.writeString(p, header + body, StandardCharsets.UTF_8);
        return p;
    }

    @Test
    @DisplayName("quality=low 的行被排除，不参与评测")
    void lowQualityExcluded(@TempDir Path dir) throws Exception {
        // 两条：一条 ok 一条 low。low 那条的方面值明显是错的，
        // 如果被算进去，会让「剧情」的指标变差。
        Path csv = writeCsv(dir, """
                a1,"剧情很烂，看不下去",NEGATIVE,NEGATIVE,UNMENTIONED,UNMENTIONED,UNMENTIONED,UNMENTIONED,UNMENTIONED,,r1,AI,true,ok,
                a2,"剧情很烂，看不下去",NEGATIVE,POSITIVE,UNMENTIONED,UNMENTIONED,UNMENTIONED,UNMENTIONED,UNMENTIONED,,r2,AI,true,low,极短文本
                """);
        var svc = new AspectEvaluationService(registry());
        Map<String, Object> out = svc.evaluate("L0", csv, 0);

        assertEquals(1, out.get("sampleCount"), "只应有 1 条被计入（low 被排除）");
    }

    @Test
    @DisplayName("reviewed=false 的行被排除（未复核的草稿不能当金标准）")
    void unreviewedExcluded(@TempDir Path dir) throws Exception {
        Path csv = writeCsv(dir, """
                a1,"剧情很烂",NEGATIVE,NEGATIVE,UNMENTIONED,UNMENTIONED,UNMENTIONED,UNMENTIONED,UNMENTIONED,,r1,AI,true,ok,
                a2,"剧情很烂",NEGATIVE,NEGATIVE,UNMENTIONED,UNMENTIONED,UNMENTIONED,UNMENTIONED,UNMENTIONED,,r2,AI,false,ok,
                """);
        var svc = new AspectEvaluationService(registry());
        Map<String, Object> out = svc.evaluate("L0", csv, 0);

        assertEquals(1, out.get("sampleCount"), "只应有 1 条（reviewed=false 被排除）");
    }

    @Test
    @DisplayName("两种口径返回的 n 不同：strict 只算双方都提及，withUnmentioned 算全量")
    void twoReportModes(@TempDir Path dir) throws Exception {
        // 三行：a1 双方都提剧情；a2 标注未提剧情；a3 标注提了但文本里没剧情锚点
        Path csv = writeCsv(dir, """
                a1,"剧情很烂",NEGATIVE,NEGATIVE,UNMENTIONED,UNMENTIONED,UNMENTIONED,UNMENTIONED,UNMENTIONED,,r1,AI,true,ok,
                a2,"画面很美",POSITIVE,UNMENTIONED,UNMENTIONED,POSITIVE,UNMENTIONED,UNMENTIONED,UNMENTIONED,,r2,AI,true,ok,
                a3,"讲了个故事",NEUTRAL,POSITIVE,UNMENTIONED,UNMENTIONED,UNMENTIONED,UNMENTIONED,UNMENTIONED,,r3,AI,true,ok,
                """);
        var svc = new AspectEvaluationService(registry());
        Map<String, Object> out = svc.evaluate("L0", csv, 0);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> strict = (List<Map<String, Object>>) out.get("strict");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> withU = (List<Map<String, Object>>) out.get("withUnmentioned");

        Map<String, Object> plotStrict = strict.stream()
                .filter(r -> "剧情".equals(r.get("aspect"))).findFirst().orElseThrow();
        Map<String, Object> plotWithU = withU.stream()
                .filter(r -> "剧情".equals(r.get("aspect"))).findFirst().orElseThrow();

        int strictN = (int) plotStrict.get("n");
        int withUN = (int) plotWithU.get("n");
        assertTrue(strictN < withUN,
                "strict 的 n 必须小于 withUnmentioned（strict 只算交集）。实际 strict="
                        + strictN + " withU=" + withUN);
        assertEquals(3, withUN, "withUnmentioned 应覆盖全部 3 条");
    }

    @Test
    @DisplayName("样本量不足时标 reliable=false 并给出说明")
    void smallSampleFlaggedUnreliable(@TempDir Path dir) throws Exception {
        // 只有 1 条提及剧情的样本，远低于 20 条门槛
        Path csv = writeCsv(dir, """
                a1,"剧情很烂",NEGATIVE,NEGATIVE,UNMENTIONED,UNMENTIONED,UNMENTIONED,UNMENTIONED,UNMENTIONED,,r1,AI,true,ok,
                """);
        var svc = new AspectEvaluationService(registry());
        Map<String, Object> out = svc.evaluate("L0", csv, 0);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> strict = (List<Map<String, Object>>) out.get("strict");
        Map<String, Object> plot = strict.stream()
                .filter(r -> "剧情".equals(r.get("aspect"))).findFirst().orElseThrow();

        assertEquals(Boolean.FALSE, plot.get("reliable"), "n=1 必须标为不可靠");
        assertNotNull(plot.get("note"), "不可靠时要有说明");
        assertTrue(String.valueOf(plot.get("note")).contains("<"),
                "说明里要写出样本量门槛，实际：" + plot.get("note"));
    }

    @Test
    @DisplayName("隐式方面检测率：被排除语境挡住的表达记为漏检")
    void implicitDetectionRateComputed(@TempDir Path dir) throws Exception {
        // 用一条真正抓不到的隐式表达：「美得想睡觉」在夸画面，
        // 而 OPINION_FALSE_POSITIVE 会把「美得想」挡掉 → 规则引擎漏检。
        //
        // 注意不能用「太拖了」——2026-11-11 给节奏维度加了观点词（拖/拖沓等），
        // 规则引擎现在能抓到它。测试要反映当前真实能力，不能停在旧认知上。
        Path csv = writeCsv(dir, """
                a1,"美得想睡觉，画面太美了",POSITIVE,UNMENTIONED,UNMENTIONED,POSITIVE,UNMENTIONED,UNMENTIONED,UNMENTIONED,pace,r1,AI,true,ok,
                """);
        var svc = new AspectEvaluationService(registry());
        Map<String, Object> out = svc.evaluate("L0", csv, 0);

        @SuppressWarnings("unchecked")
        Map<String, Object> implicit = (Map<String, Object>) out.get("implicit");
        assertEquals(1, implicit.get("total"), "应有 1 个隐式方面实例");
        assertEquals(1, implicit.get("missed"), "该表达被排除语境挡住，规则引擎抓不到");
        assertEquals(0.0, ((Number) implicit.get("detectionRate")).doubleValue(), 1e-9);
    }

    @Test
    @DisplayName("观点词扩展能抓到的隐式表达，不应记为漏检")
    void implicitDetection_opinionLexiconCaught(@TempDir Path dir) throws Exception {
        // 「太拖了」没有"节奏"二字，但观点词扩展后能抓到。
        // 这条守的是"观点词扩展确实生效"——哪天被删掉，这里会红。
        Path csv = writeCsv(dir, """
                a1,"太拖了，中间看睡着了",NEGATIVE,UNMENTIONED,UNMENTIONED,UNMENTIONED,UNMENTIONED,NEGATIVE,UNMENTIONED,pace,r1,AI,true,ok,
                """);
        var svc = new AspectEvaluationService(registry());
        Map<String, Object> out = svc.evaluate("L0", csv, 0);

        @SuppressWarnings("unchecked")
        Map<String, Object> implicit = (Map<String, Object>) out.get("implicit");
        assertEquals(1, implicit.get("total"));
        assertEquals(0, implicit.get("missed"),
                "观点词扩展后「拖」能被抓到，不该记为漏检");
    }

    @Test
    @DisplayName("检出行为统计：开口率与提及召回率")
    void mentionBehaviorComputed(@TempDir Path dir) throws Exception {
        Path csv = writeCsv(dir, """
                a1,"剧情很烂",NEGATIVE,NEGATIVE,UNMENTIONED,UNMENTIONED,UNMENTIONED,UNMENTIONED,UNMENTIONED,,r1,AI,true,ok,
                a2,"画面很美",POSITIVE,UNMENTIONED,UNMENTIONED,POSITIVE,UNMENTIONED,UNMENTIONED,UNMENTIONED,,r2,AI,true,ok,
                """);
        var svc = new AspectEvaluationService(registry());
        Map<String, Object> out = svc.evaluate("L0", csv, 0);

        @SuppressWarnings("unchecked")
        Map<String, Object> b = (Map<String, Object>) out.get("mentionBehavior");
        assertNotNull(b.get("mentionRecall"));
        assertTrue(((Number) b.get("predMentionRate")).doubleValue() >= 0);
        assertTrue(((Number) b.get("goldMentionRate")).doubleValue() >= 0);
    }

    @Test
    @DisplayName("标注集全部被过滤时明确报错，而不是返回一堆 0")
    void allFiltered_throws(@TempDir Path dir) throws Exception {
        Path csv = writeCsv(dir, """
                a1,"剧情很烂",NEGATIVE,NEGATIVE,UNMENTIONED,UNMENTIONED,UNMENTIONED,UNMENTIONED,UNMENTIONED,,r1,AI,false,low,测试
                """);
        var svc = new AspectEvaluationService(registry());
        // 全被过滤 → 应抛异常，而不是返回 sampleCount=0 的空报告
        assertThrows(IllegalStateException.class, () -> svc.evaluate("L0", csv, 0));
    }
}
