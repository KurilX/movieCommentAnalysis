package com.moviereview.evaluation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.moviereview.sentiment.AnalyzerRegistry;
import com.moviereview.sentiment.SentimentAnalyzer;
import com.moviereview.sentiment.SentimentPolarity;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 评测服务 —— 把已有的 {@link Evaluator} / {@link ThetaSensitivityAnalyzer}
 * 接到 HTTP 上，让论文实验章节的表格能从系统里点出来。
 *
 * 在此之前这些能力有代码、有单测，但**没有任何出口**：
 * 后台「模型效果对比」图是一张写死 {@code [0.374, null, null]} 的假图。
 *
 * 三条设计要点：
 *
 * 1. **不新增测试接缝**。评测只是 {@link SentimentAnalyzer#analyze(String)} 的批量调用，
 *    与其它功能共用同一个接缝（AGENTS.md 硬约束 1）。
 *
 * 2. **L1 必须异步**。实测单条 L1 约 3.6 秒，240 条要十几分钟 ——
 *    同步接口会让浏览器超时、Tomcat 线程被占死。L0/L2 则快得多（0.26 ms / 90 ms），
 *    同步返回即可。所以按"估算耗时"决定同步还是异步，而不是一刀切。
 *
 * 3. **一致率（agreement）也要给**。只看各自的 Accuracy 无法回答
 *    "这两个模型是不是在同一批样本上达成了相同判断"，
 *    而这恰恰是论文里讨论 L0/L2/L1 差异时最有说服力的一句话。
 */
@Slf4j
@Service
public class EvaluationService {

    /** 单次评测的样本上限。超过这个数就不是"评测"而是"跑批"。 */
    private static final int MAX_SAMPLES = 500;

    /** 预计耗时超过这个值就转异步（毫秒）。 */
    private static final long ASYNC_THRESHOLD_MS = 20_000;

    private final AnalyzerRegistry analyzerRegistry;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ThetaSensitivityAnalyzer thetaAnalyzer = new ThetaSensitivityAnalyzer();

    /** 评测集路径（相对启动目录 backend/ 解析）。 */
    private final Path evalSetPath;

    /** 异步任务表。内存实现：评测不是持久化数据，重启丢失可接受。 */
    private final Map<String, EvaluationJob> jobs = new ConcurrentHashMap<>();

    public EvaluationService(
            AnalyzerRegistry analyzerRegistry,
            @Value("${app.analysis.eval.set-path:../data/annotations/eval-set.csv}")
            String evalSetPath) {
        this.analyzerRegistry = analyzerRegistry;
        this.evalSetPath = Path.of(evalSetPath);
    }

    /** 评测集是否就绪。 */
    public boolean evalSetAvailable() {
        return Files.exists(evalSetPath);
    }

    /** 评测集信息，供前端展示"这次评测用的是什么数据"。 */
    public Map<String, Object> evalSetInfo() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("path", evalSetPath.toAbsolutePath().toString());
        m.put("available", evalSetAvailable());
        if (!evalSetAvailable()) {
            m.put("hint", "运行 data/scripts/build_eval_set.py 生成评测集");
            return m;
        }
        try {
            List<EvalSample> samples = loadSamples();
            m.put("sampleCount", samples.size());
            m.put("distribution", distribution(samples));
            // 金标准的来历必须说清楚，别让人以为这是人工标注的 gold
            m.put("goldenStandard", goldenStandardNote());
        } catch (Exception e) {
            m.put("error", e.getMessage());
        }
        return m;
    }

    /** 跑一次多模型对比（同步）。 */
    public EvaluationReport compare(List<String> models, int limit) throws Exception {
        List<EvalSample> samples = loadSamples();
        if (limit > 0 && limit < samples.size()) {
            samples = samples.subList(0, limit);
        }
        if (samples.size() > MAX_SAMPLES) {
            samples = samples.subList(0, MAX_SAMPLES);
        }

        List<String> keys = resolveModels(models);
        List<SentimentAnalyzer> analyzers = new ArrayList<>();
        for (String key : keys) {
            analyzers.add(analyzerRegistry.resolve(key));
        }

        Map<String, List<String>> predictions = new LinkedHashMap<>();
        Map<String, Map<String, Integer>> confusion = new LinkedHashMap<>();
        Map<String, Double> accuracy = new LinkedHashMap<>();
        Map<String, Double> macroF1 = new LinkedHashMap<>();
        Map<String, Double> macroP = new LinkedHashMap<>();
        Map<String, Double> macroR = new LinkedHashMap<>();
        Map<String, Long> elapsedMs = new LinkedHashMap<>();
        Map<String, Integer> failures = new LinkedHashMap<>();
        Map<String, Integer> evaluated = new LinkedHashMap<>();

        // ⚠️ 每个模型只跑一遍，预测存下来复用。
        //
        // 直觉写法是"先 evaluator.evaluate() 算指标，再 agreement() 两两对比" ——
        // 那样每个模型会跑 O(n) 次、两两对比再跑 O(n²) 次；
        // 240 条能差出几十秒。评测是纯函数，缓存预测不改变正确性。
        for (SentimentAnalyzer analyzer : analyzers) {
            long start = System.currentTimeMillis();
            ClassificationMetrics metrics = new ClassificationMetrics();
            Map<String, Integer> cm = new LinkedHashMap<>();
            for (SentimentPolarity a : SentimentPolarity.values()) {
                for (SentimentPolarity p : SentimentPolarity.values()) {
                    cm.put(Metric.confusionKey(a, p), 0);
                }
            }
            List<String> preds = new ArrayList<>(samples.size());
            int failed = 0;
            for (EvalSample sample : samples) {
                SentimentPolarity predicted;
                try {
                    predicted = analyzer.analyze(sample.text()).polarity();
                } catch (Exception e) {
                    // 单条失败不该让整批评测崩掉 —— 实测 240 条全量跑时，
                    // 一条模型输出被截断就把整个任务打挂了，等于一条坏数据废掉整份实验。
                    // 失败条目标 UNKNOWN 并计数，指标只统计成功的部分，失败数如实上报。
                    failed++;
                    preds.add("UNKNOWN");
                    continue;
                }
                preds.add(predicted.name());
                cm.merge(Metric.confusionKey(sample.goldenPolarity(), predicted), 1, Integer::sum);
                metrics.record(sample.goldenPolarity(), predicted);
            }
            if (failed > 0) {
                log.warn("{} 有 {} 条样本分析失败，已从指标中排除", analyzer.name(), failed);
            }
            failures.put(analyzer.name(), failed);
            // 分母是"实际记录过的样本数"，失败的不进分母 ——
            // 所以 Accuracy 只代表"成功分析的部分"，这个口径必须在报告里讲清楚。
            evaluated.put(analyzer.name(), metrics.total());

            elapsedMs.put(analyzer.name(), System.currentTimeMillis() - start);
            predictions.put(analyzer.name(), preds);
            confusion.put(analyzer.name(), cm);
            accuracy.put(analyzer.name(), metrics.accuracy());
            macroF1.put(analyzer.name(), metrics.macroF1());
            macroP.put(analyzer.name(), metrics.macroPrecision());
            macroR.put(analyzer.name(), metrics.macroRecall());
        }

        // 两两一致率：直接用缓存的预测比，不再重跑
        List<Map<String, Object>> agreements = new ArrayList<>();
        for (int i = 0; i < analyzers.size(); i++) {
            for (int j = i + 1; j < analyzers.size(); j++) {
                String a = analyzers.get(i).name();
                String b = analyzers.get(j).name();
                List<String> pa = predictions.get(a);
                List<String> pb = predictions.get(b);
                int same = 0;
                int comparable = 0;
                for (int k = 0; k < pa.size(); k++) {
                    // 任一方失败的不参与一致率，否则"都失败"会被算成"一致"
                    if ("UNKNOWN".equals(pa.get(k)) || "UNKNOWN".equals(pb.get(k))) {
                        continue;
                    }
                    comparable++;
                    if (pa.get(k).equals(pb.get(k))) {
                        same++;
                    }
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("modelA", a);
                row.put("modelB", b);
                row.put("agreement", round4(comparable == 0 ? 0.0 : (double) same / comparable));
                row.put("comparableCount", comparable);
                agreements.add(row);
            }
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        for (SentimentAnalyzer analyzer : analyzers) {
            String name = analyzer.name();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("model", name);
            row.put("accuracy", round4(accuracy.get(name)));
            row.put("macroPrecision", round4(macroP.get(name)));
            row.put("macroRecall", round4(macroR.get(name)));
            row.put("macroF1", round4(macroF1.get(name)));
            row.put("elapsedMs", elapsedMs.get(name));
            row.put("confusionMatrix", confusion.get(name));
            // 失败条数与实际计入的样本数如实上报：0 也要给，
            // 否则"没报"和"没有失败"分不清
            row.put("failedCount", failures.getOrDefault(name, 0));
            row.put("evaluatedCount", evaluated.getOrDefault(name, 0));
            rows.add(row);
        }

        return new EvaluationReport(samples.size(), rows, agreements,
                distribution(samples), goldenStandardNote());
    }

    /**
     * θ 敏感性扫描（仅 L2 有意义 —— 它输出正负概率）。
     *
     * 从 L2 的 rawJson 快照取概率复算，不新增"取概率"的接口（AGENTS.md 硬约束 1）。
     */
    public Map<String, Object> thetaSensitivity(int limit) throws Exception {
        List<EvalSample> samples = loadSamples();
        if (limit > 0 && limit < samples.size()) {
            samples = samples.subList(0, limit);
        }
        if (samples.size() > MAX_SAMPLES) {
            samples = samples.subList(0, MAX_SAMPLES);
        }
        if (!analyzerRegistry.availableKeys().contains(AnalyzerRegistry.L2)) {
            throw new IllegalStateException("L2 不可用，θ 敏感性分析需要 L2 的正负概率");
        }
        SentimentAnalyzer l2 = analyzerRegistry.resolve(AnalyzerRegistry.L2);

        List<BinaryLabeledSample> binary = new ArrayList<>(samples.size());
        for (EvalSample s : samples) {
            var r = l2.analyze(s.text());
            double[] probs = parseProbabilities(r.rawJson());
            if (probs == null) {
                continue;
            }
            binary.add(new BinaryLabeledSample(s.id(), s.text(), probs[0], probs[1],
                    s.goldenPolarity()));
        }
        if (binary.isEmpty()) {
            throw new IllegalStateException("无法从 L2 输出中解析出概率，θ 曲线无法生成");
        }

        List<ThetaSensitivityAnalyzer.ThetaPoint> points =
                thetaAnalyzer.scan(binary, 0.05, 0.50, 0.05);
        var best = thetaAnalyzer.findBest(points);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sampleCount", binary.size());
        out.put("bestTheta", best.theta());
        out.put("bestAccuracy", round4(best.accuracy()));
        out.put("bestMacroF1", round4(best.macroF1()));
        List<Map<String, Object>> curve = new ArrayList<>();
        for (var p : points) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("theta", p.theta());
            row.put("accuracy", round4(p.accuracy()));
            row.put("macroF1", round4(p.macroF1()));
            row.put("neutralRatio", round4(p.neutralRatio()));
            curve.add(row);
        }
        out.put("curve", curve);
        return out;
    }

    // ========== 异步任务（L1 太长，必须后台跑） ==========

    /** 估算：跑这组模型大概要多久。 */
    public long estimateMillis(List<String> models, int sampleCount) {
        long per = 0;
        for (String key : resolveModels(models)) {
            if (AnalyzerRegistry.L1.equals(key)) {
                per = Math.max(per, 3600);      // 实测 L1 约 3.6 s/条
            } else if (AnalyzerRegistry.L2.equals(key)) {
                per = Math.max(per, 90);        // 实测 L2 约 90 ms/条
            } else {
                per = Math.max(per, 1);
            }
        }
        return per * sampleCount;
    }

    public boolean needsAsync(List<String> models, int sampleCount) {
        return estimateMillis(models, sampleCount) > ASYNC_THRESHOLD_MS;
    }

    /** 提交异步评测任务，立即返回 taskId。 */
    public synchronized String submitAsync(List<String> models, int limit) {
        String taskId = java.util.UUID.randomUUID().toString();
        EvaluationJob job = new EvaluationJob(taskId);
        jobs.put(taskId, job);

        Thread worker = new Thread(() -> {
            try {
                job.state.set("RUNNING");
                long start = System.currentTimeMillis();
                EvaluationReport report = compare(models, limit);
                job.report.set(report);
                job.elapsedMs = System.currentTimeMillis() - start;
                job.state.set("DONE");
                log.info("异步评测完成：{}，耗时 {} ms", taskId, job.elapsedMs);
            } catch (Exception e) {
                job.error.set(e.getMessage());
                job.state.set("FAILED");
                log.warn("异步评测失败：{}", e.getMessage());
            }
        }, "eval-" + taskId);
        worker.setDaemon(true);
        worker.start();
        return taskId;
    }

    /** 查询异步任务。 */
    public EvaluationJob job(String taskId) {
        return jobs.get(taskId);
    }

    /** 异步任务状态。 */
    public static class EvaluationJob {
        private final String taskId;
        public final AtomicReference<String> state = new AtomicReference<>("PENDING");
        public final AtomicReference<EvaluationReport> report = new AtomicReference<>();
        public final AtomicReference<String> error = new AtomicReference<>();
        public volatile long elapsedMs;

        public EvaluationJob(String taskId) {
            this.taskId = taskId;
        }

        public String taskId() {
            return taskId;
        }
    }

    // ========== 辅助 ==========

    /** 评测报告。 */
    public record EvaluationReport(
            int sampleCount,
            List<Map<String, Object>> models,
            List<Map<String, Object>> agreements,
            Map<String, Integer> distribution,
            String goldenStandardNote
    ) {}

    private List<EvalSample> loadSamples() throws Exception {
        if (!Files.exists(evalSetPath)) {
            throw new IllegalStateException(
                    "评测集不存在：" + evalSetPath.toAbsolutePath()
                            + "（运行 data/scripts/build_eval_set.py 生成）");
        }
        return new TestSetLoader().loadFromCsv(evalSetPath);
    }

    private List<String> resolveModels(List<String> requested) {
        if (requested == null || requested.isEmpty()) {
            List<String> all = new ArrayList<>();
            for (String key : List.of(AnalyzerRegistry.L0, AnalyzerRegistry.L2, AnalyzerRegistry.L1)) {
                if (analyzerRegistry.availableKeys().contains(key)) {
                    all.add(key);
                }
            }
            return all;
        }
        return requested;
    }

    /** 从 L2 的 rawJson 快照里取正负概率。 */
    private double[] parseProbabilities(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return null;
        }
        try {
            var node = objectMapper.readTree(rawJson);
            if (!node.has("posProb") || !node.has("negProb")) {
                return null;
            }
            return new double[]{node.get("posProb").asDouble(), node.get("negProb").asDouble()};
        } catch (Exception e) {
            return null;
        }
    }

    private Map<String, Integer> distribution(List<EvalSample> samples) {
        Map<String, Integer> d = new LinkedHashMap<>();
        d.put("POSITIVE", 0);
        d.put("NEUTRAL", 0);
        d.put("NEGATIVE", 0);
        for (EvalSample s : samples) {
            d.merge(s.goldenPolarity().name(), 1, Integer::sum);
        }
        return d;
    }

    private String goldenStandardNote() {
        return "金标准为豆瓣星级映射（4-5星=正面 / 3星=中性 / 1-2星=负面），"
                + "非人工情感标注。星级中包含与文本情感无关的评价（如因厌恶演员打低分），"
                + "故指标应视为上界参考，论文须在局限一节如实说明。";
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }
}
