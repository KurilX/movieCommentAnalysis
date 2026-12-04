package com.moviereview.aspect;

import com.moviereview.sentiment.AnalysisResult;
import com.moviereview.sentiment.SentimentAnalyzer;
import com.moviereview.sentiment.SentimentPolarity;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 语义方面分析器：直接采用分析器自己输出的方面判定，不再二次锚定。
 *
 * ## 为什么需要它
 *
 * 在此之前**所有模型走的是同一条方面路径**：{@link RuleBasedAspectAnalyzer}
 * 拿锚点词做方面识别，只把子句级极性交给下层分析器。于是出现了一个
 * 「测试里成立、系统里不成立」的假象：
 *
 * - {@code L1LlmAnalyzer.parseResponse} 认真解析了模型给出的六维语义判定；
 * - 但业务路径（{@code AnalysisService.compute} → {@code toAspectRows}）
 *   一律用 {@code aspectAnalyzer}，而对 L1 它返回的仍是规则锚定；
 * - 结果：**L1 的语义方面结果只被单测断言过，生产环境从未被使用**。
 *
 * 直接后果是评测口径失真：文档里写「L1 的方面级是真正基于语义的」，
 * 而三方案在方面级上的差异其实只来自子句极性，方面锚定完全相同。
 *
 * ## 为什么放在这里而不是改 RuleBasedAspectAnalyzer
 *
 * 两个类解决的是两件不同的事，合在一起会让「规则锚定」与「模型语义」的
 * 差异彻底看不见 —— 而那正是本课题最想量化的东西（隐式方面漏检）。
 * 分开之后，同一个标注集上跑 L0（规则）与 L1（语义）才有可比的实验意义。
 *
 * ## 与规则口径的对齐
 *
 * 两件事必须一致，否则同一个界面会自相矛盾：
 * 1. **未提及 = sampleCount 0**。模型答 UNMENTIONED 时，{@link AspectResult#unmentioned}
 *    给出 mentioned=false、置信度 0、触发词空，与规则口径同形。
 * 2. **六个维度全返回**（含界面不展示的台词），评测与展示各自取用。
 *
 * 触发词留空而不是拿维度名冒充：模型输出里没有「命中了哪个词」这种信息，
 * 用维度名填充会让界面出现「触发词：剧情」的自证循环（同 AGENTS.md 第 21 条）。
 */
public class SemanticAspectAnalyzer implements AspectAnalyzer {

    /** 六个维度，顺序与规则口径一致（界面按此顺序展示）。 */
    public static final List<String> ASPECT_NAMES = List.of(
            "剧情", "演技", "画面特效", "配乐音效", "节奏", "台词");

    private final SentimentAnalyzer analyzer;

    public SemanticAspectAnalyzer(SentimentAnalyzer analyzer) {
        if (analyzer == null) {
            throw new IllegalArgumentException("analyzer 不能为空");
        }
        this.analyzer = analyzer;
    }

    /** 底层分析器（调用方据此判断能否复用同一次分析结果，省掉一次模型调用）。 */
    public SentimentAnalyzer source() {
        return analyzer;
    }

    @Override
    public Map<String, AspectResult> analyze(String text) {
        return fromResult(analyzer.analyze(text));
    }

    /**
     * 从已有的分析结果里取方面，**不重新调用模型**。
     *
     * 为什么需要：{@code AnalysisService.compute} 本来就要跑一次 {@code analyze()}
     * 拿文档级极性，若方面再跑一次，L1 上等于一条评论付两次模型调用
     * （单条约 2.4 s，全库重跑就是翻倍）。这里直接复用同一份结果。
     */
    public Map<String, AspectResult> fromResult(AnalysisResult result) {
        if (result == null) {
            throw new IllegalArgumentException("分析结果不能为空");
        }
        Map<String, AnalysisResult.AspectScore> raw = result.aspects();
        Map<String, AspectResult> out = new LinkedHashMap<>();
        for (String name : ASPECT_NAMES) {
            AnalysisResult.AspectScore score = raw == null ? null : raw.get(name);
            if (score == null || score.sampleCount() <= 0) {
                out.put(name, AspectResult.unmentioned(name));
                continue;
            }
            SentimentPolarity polarity = score.polarity() == null
                    ? SentimentPolarity.NEUTRAL : score.polarity();
            out.put(name, AspectResult.of(name, polarity, score.confidence(),
                    score.sampleCount(), List.of()));
        }
        return out;
    }

    @Override
    public Map<String, AspectAggregate> aggregate(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            throw new IllegalArgumentException("texts 不能为空");
        }
        Map<String, PolarityCounts> counters = new LinkedHashMap<>();
        for (String name : ASPECT_NAMES) {
            counters.put(name, new PolarityCounts());
        }
        for (String text : texts) {
            for (Map.Entry<String, AspectResult> e : analyze(text).entrySet()) {
                if (e.getValue().mentioned()) {
                    counters.get(e.getKey()).increment(e.getValue().polarity());
                }
            }
        }
        Map<String, AspectAggregate> out = new LinkedHashMap<>();
        for (Map.Entry<String, PolarityCounts> e : counters.entrySet()) {
            PolarityCounts c = e.getValue();
            int pos = c.positive(), neu = c.neutral(), neg = c.negative(), total = c.total();
            out.put(e.getKey(), new AspectAggregate(e.getKey(), total, pos, neu, neg,
                    AspectAggregate.rawScore(pos, total),
                    AspectAggregate.smoothedScore(pos, total),
                    AspectAggregate.sufficientData(total)));
        }
        return out;
    }

    @Override
    public List<String> aspectNames() {
        return ASPECT_NAMES;
    }

    @Override
    public String toString() {
        return "SemanticAspect[" + analyzer.name() + "]";
    }
}
