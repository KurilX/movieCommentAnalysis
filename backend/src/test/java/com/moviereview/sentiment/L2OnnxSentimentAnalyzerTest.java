package com.moviereview.sentiment;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * L2 本地 ONNX 深度模型测试。
 *
 * 测试接缝：{@link SentimentAnalyzer#analyze(String)}（与 L0 相同）。
 *
 * 注意：ONNX 模型文件（约 100 MB）不提交 Git。测试通过 {@code @EnabledIf} 条件执行：
 * - 若模型文件存在，跑完整推理测试
 * - 若模型文件不存在，跳过推理测试，只跑契约测试（null/空白抛异常、name() 返回值）
 */
class L2OnnxSentimentAnalyzerTest {

    /**
     * 模型位置的候选路径。
     *
     * 测试的工作目录是 {@code backend/}（Maven 约定），而模型落在仓库根的
     * {@code ml/models/}。从前这里只写 {@code ml/models/...}，于是**永远探测不到**，
     * 4 个推理测试永远跳过 —— 模型导出与否看起来完全一样，这本身就是个坑。
     * 现在两个位置都探，模型放哪边都能跑。
     */
    private static final List<Path> MODEL_CANDIDATES = List.of(
            Path.of("../ml/models/sentiment.onnx"),
            Path.of("ml/models/sentiment.onnx")
    );
    private static final List<Path> TOKENIZER_CANDIDATES = List.of(
            Path.of("../ml/models/tokenizer"),
            Path.of("ml/models/tokenizer")
    );

    private static Path modelPath() {
        for (Path p : MODEL_CANDIDATES) {
            if (Files.exists(p)) return p;
        }
        return MODEL_CANDIDATES.get(0);   // 都找不到时返回首选路径，供"应抛异常"的断言使用
    }

    private static Path tokenizerPath() {
        for (Path p : TOKENIZER_CANDIDATES) {
            if (Files.isDirectory(p)) return p;
        }
        return TOKENIZER_CANDIDATES.get(0);
    }

    private static boolean modelAvailable() {
        for (Path m : MODEL_CANDIDATES) {
            for (Path t : TOKENIZER_CANDIDATES) {
                if (Files.exists(m) && Files.isDirectory(t)) {
                    return true;
                }
            }
        }
        return false;
    }

    private L2OnnxSentimentAnalyzer createAnalyzer() {
        return new L2OnnxSentimentAnalyzer(modelPath(), tokenizerPath());
    }

    @Test
    @DisplayName("name() - 返回 'L2-onnx'")
    void name_returnsL2Onnx() {
        if (!modelAvailable()) {
            // 模型不存在时，构造函数应抛出明确异常
            assertThrows(IllegalArgumentException.class, this::createAnalyzer);
            return;
        }
        assertEquals("L2-onnx", createAnalyzer().name());
    }

    @Test
    @DisplayName("analyze - null 文本抛 IllegalArgumentException")
    void analyze_null_throws() {
        if (!modelAvailable()) {
            assertThrows(IllegalArgumentException.class, this::createAnalyzer);
            return;
        }
        L2OnnxSentimentAnalyzer analyzer = createAnalyzer();
        assertThrows(IllegalArgumentException.class, () -> analyzer.analyze(null));
    }

    @Test
    @DisplayName("analyze - 空白文本抛 IllegalArgumentException")
    void analyze_blank_throws() {
        if (!modelAvailable()) {
            assertThrows(IllegalArgumentException.class, this::createAnalyzer);
            return;
        }
        L2OnnxSentimentAnalyzer analyzer = createAnalyzer();
        assertThrows(IllegalArgumentException.class, () -> analyzer.analyze("   "));
    }

    @Test
    @EnabledIf("modelAvailable")
    @DisplayName("analyze - 显式正面评论应判为 POSITIVE")
    void analyze_positive_returnsPositive() {
        AnalysisResult result = createAnalyzer().analyze("这部电影太好看了，强烈推荐");
        assertEquals(SentimentPolarity.POSITIVE, result.polarity());
    }

    @Test
    @EnabledIf("modelAvailable")
    @DisplayName("analyze - 显式负面评论应判为 NEGATIVE")
    void analyze_negative_returnsNegative() {
        AnalysisResult result = createAnalyzer().analyze("剧情拖沓，演技尴尬，浪费时间");
        assertEquals(SentimentPolarity.NEGATIVE, result.polarity());
    }

    @Test
    @EnabledIf("modelAvailable")
    @DisplayName("analyze - 输出包含置信度在 [0,1] 区间")
    void analyze_confidenceInRange() {
        AnalysisResult result = createAnalyzer().analyze("还行");
        assertTrue(result.confidence() >= 0.0 && result.confidence() <= 1.0,
                "置信度应在 [0,1]，实际：" + result.confidence());
    }

    @Test
    @EnabledIf("modelAvailable")
    @DisplayName("analyze - rawJson 不为空")
    void analyze_rawJsonNotEmpty() {
        AnalysisResult result = createAnalyzer().analyze("不错");
        assertNotNull(result.rawJson());
        assertFalse(result.rawJson().isBlank());
    }

    @Test
    @EnabledIf("modelAvailable")
    @DisplayName("analyze - rawJson 快照带正负概率与 θ（供 θ 曲线复算）")
    void analyze_rawJsonCarriesProbabilitiesAndTheta() {
        AnalysisResult result = createAnalyzer().analyze("剧情紧凑");
        String raw = result.rawJson();
        assertTrue(raw.contains("posProb"), "快照应含 posProb，实际：" + raw);
        assertTrue(raw.contains("negProb"), "快照应含 negProb，实际：" + raw);
        assertTrue(raw.contains("theta"), "快照应含 theta，实际：" + raw);
    }

    @Test
    @DisplayName("出厂 θ 为 0.2（与改动前硬写值一致）")
    void theta_defaultsToPointTwo() {
        if (!modelAvailable()) {
            return;
        }
        assertEquals(0.2, createAnalyzer().theta(), 1e-9);
    }

    @Test
    @DisplayName("θ 可配置：构造器接受自定义阈值")
    void theta_configurable() {
        if (!modelAvailable()) {
            return;
        }
        assertEquals(0.35,
                new L2OnnxSentimentAnalyzer(modelPath(), tokenizerPath(), 0.35).theta(), 1e-9);
    }
}
