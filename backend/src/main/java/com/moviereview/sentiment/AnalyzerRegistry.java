package com.moviereview.sentiment;

import com.moviereview.aspect.AspectAnalyzer;
import com.moviereview.aspect.RuleBasedAspectAnalyzer;
import com.moviereview.aspect.SemanticAspectAnalyzer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 分析器注册表 —— 全系统唯一知道"有哪些模型、谁能用、默认用谁"的地方。
 *
 * 为什么需要它：在此之前，各处各自 {@code new L0RuleSentimentAnalyzer()}，
 * 于是"多模型"只存在于界面上（前端有 L0/L2/L1 三个按钮，后端永远跑 L0）。
 * 装配集中到这一处之后，加模型只改这里。
 *
 * 三条硬规则：
 * 1. **静默降级是一等禁忌**。请求的同步模型（L0/L2）不可用时抛
 *    {@link ModelUnavailableException}，绝不换成 L0 顶替。
 * 2. **L1 是例外**。它在架构里是异步兜底臂，不可用时由调用方按约定降级并标注，
 *    不走异常（否则每次提交都得先失败一次）。
 * 3. **可用性判定要给出原因**。只说"不可用"等于没说，换台机器部署时无从下手。
 */
@Slf4j
@Component
public class AnalyzerRegistry {

    /** 模型标识。顺序即展示顺序。 */
    public static final String L0 = "L0";
    public static final String L2 = "L2";
    public static final String L1 = "L1";

    private static final Set<String> KEYS = Set.of(L0, L2, L1);

    /** L0 恒定可用：纯内存词典，零外部依赖。 */
    private final SentimentAnalyzer l0 = new L0RuleSentimentAnalyzer();

    /** L2 启动时探测，加载失败则记原因并判不可用。 */
    private SentimentAnalyzer l2;
    private String l2UnavailableReason;

    /** L1 需要 API Key；未配置即"未接入"。 */
    private SentimentAnalyzer l1;
    private String l1UnavailableReason;

    private final String defaultKey;

    /**
     * 生产构造器（Spring 注入）。
     *
     * 用构造器注入而不是字段注入，是为了让测试能直接造一个"模型文件不存在"的注册表，
     * 从而验证可用性判定与"不可用必须报错"这两条核心行为。
     */
    public AnalyzerRegistry(
            @Value("${app.analysis.model.default-key:L0}") String defaultKey,
            @Value("${app.analysis.model.l2.model-path:../ml/models/sentiment.onnx}") String l2ModelPath,
            @Value("${app.analysis.model.l2.tokenizer-path:../ml/models/tokenizer}") String l2TokenizerPath,
            @Value("${app.analysis.model.l2.theta:0.2}") double l2Theta,
            @Value("${app.analysis.model.l1.api-key:}") String l1ApiKey,
            @Value("${app.analysis.model.l1.endpoint:}") String l1Endpoint,
            @Value("${app.analysis.model.l1.model:}") String l1Model,
            @Value("${app.analysis.model.l1.timeout-seconds:20}") int l1TimeoutSeconds) {
        this.defaultKey = defaultKey;
        probeL2(l2ModelPath, l2TokenizerPath, l2Theta);
        probeL1(l1ApiKey, l1Endpoint, l1Model, l1TimeoutSeconds);
        log.info("分析器注册表就绪，默认模型={}，可用模型={}", defaultKey(), availableKeys());
    }

    /**
     * L1 预热：应用启动后在后台打一次真实请求，把冷启动成本吃掉。
     *
     * 为什么需要：实测 L1 **首次**调用约 10.5 秒，之后稳定在 2.1–2.4 秒。
     * 那 8 秒全是首次初始化开销（Jackson 类加载、HTTP 连接池、TLS/代理握手）。
     * 演示时第一次点"开始分析"就卡十秒，是最容易让人以为系统挂了的时刻。
     *
     * 刻意用后台线程 + 吞掉异常：预热失败不能影响启动，
     * 也不能因为预热就把 L1 判成不可用（可能只是那一瞬间网络抖了）。
     */
    @jakarta.annotation.PostConstruct
    void warmUpLlm() {
        if (l1 == null) {
            return;
        }
        Thread t = new Thread(() -> {
            long start = System.currentTimeMillis();
            try {
                l1.analyze("预热");
                log.info("L1 预热完成，耗时 {} ms", System.currentTimeMillis() - start);
            } catch (Exception e) {
                log.warn("L1 预热失败（不影响使用，首次调用会慢一些）：{}", e.getMessage());
            }
        }, "l1-warmup");
        t.setDaemon(true);   // 守护线程：不阻止 JVM 退出
        t.start();
    }

    /** 当前默认模型标识（配置给了非法值时回落到 L0 并告警）。 */
    public String defaultKey() {
        if (defaultKey == null || defaultKey.isBlank()) {
            return L0;
        }
        String normalized = defaultKey.trim().toUpperCase(Locale.ROOT);
        if (!KEYS.contains(normalized)) {
            log.warn("配置的默认模型 {} 不是合法标识，回落到 {}", defaultKey, L0);
            return L0;
        }
        return normalized;
    }

    /**
     * 按标识解析分析器。
     *
     * @throws UnknownModelException     标识不认识（调用方写错）
     * @throws ModelUnavailableException 认得但当前用不了
     */
    public SentimentAnalyzer resolve(String key) {
        String normalized = normalize(key);
        return switch (normalized) {
            case L0 -> l0;
            case L2 -> {
                if (l2 == null) {
                    throw new ModelUnavailableException(L2, l2UnavailableReason);
                }
                yield l2;
            }
            case L1 -> {
                if (l1 == null) {
                    throw new ModelUnavailableException(L1, l1UnavailableReason);
                }
                yield l1;
            }
            default -> throw new UnknownModelException(key, KEYS);
        };
    }

    /**
     * 解析方面级分析器。
     *
     * **两种形态，按模型能力区分**：
     *
     * | 模型 | 方面识别方式 | 说明 |
     * |---|---|---|
     * | L0 / L2 | {@link RuleBasedAspectAnalyzer} | 锚点词匹配 + 子句极性；L2 只影响子句极性 |
     * | L1 | {@link SemanticAspectAnalyzer} | 直接采用模型给出的六维语义判定 |
     *
     * ## 为什么 L1 必须走语义路径
     *
     * 在此之前这里无条件返回 {@code new RuleBasedAspectAnalyzer(resolve(key))}，
     * 于是 L1 认真解析出的语义方面结果**从未进入业务路径** ——
     * 文档里「L1 的方面级是真正基于语义的」只在单测里成立。
     * 评测时三方案的方面锚定因此完全相同，差异只来自子句极性，
     * 这在方法论上是错的：它测不出「语义方法能不能抓到隐式方面」。
     *
     * L1 不可用时仍回落 L0 规则（方面级不走进程外调用，且调用方已因主分析不可用而提前报错）。
     */
    public AspectAnalyzer aspectAnalyzer(String key) {
        String normalized = normalize(key);
        if (L1.equals(normalized)) {
            if (l1 == null) {
                return new RuleBasedAspectAnalyzer(l0);
            }
            return new SemanticAspectAnalyzer(l1);
        }
        return new RuleBasedAspectAnalyzer(resolve(normalized));
    }

    /**
     * 方面识别方式标识，供能力接口与评测报告说明「这次评测测的是什么」。
     *
     * 不加这个字段的话，L0 与 L1 的方面级数字看起来是「同一套方法换个模型」，
     * 实际是两种方法论 —— 论文与界面都必须能看出这个区别。
     */
    public String aspectStrategy(String key) {
        return L1.equals(normalize(key)) && l1 != null ? "SEMANTIC" : "RULE_ANCHOR";
    }

    /** 默认模型的方面分析器。 */
    public AspectAnalyzer defaultAspectAnalyzer() {
        return aspectAnalyzer(defaultKey());
    }

    /** 各模型能力列表（供能力查询接口与后台展示）。 */
    public List<ModelCapability> capabilities() {
        List<ModelCapability> out = new ArrayList<>(3);
        String def = defaultKey();
        out.add(new ModelCapability(L0, l0.name(), true, null, L0.equals(def)));
        out.add(new ModelCapability(L2,
                l2 != null ? l2.name() : "L2-onnx",
                l2 != null,
                l2UnavailableReason,
                L2.equals(def)));
        out.add(new ModelCapability(L1,
                l1 != null ? l1.name() : "L1-llm",
                l1 != null,
                l1UnavailableReason,
                L1.equals(def)));
        return out;
    }

    /** 能力快照，按标识索引。 */
    public Map<String, ModelCapability> capabilityMap() {
        Map<String, ModelCapability> m = new LinkedHashMap<>();
        for (ModelCapability c : capabilities()) {
            m.put(c.key(), c);
        }
        return m;
    }

    /** 当前可用的模型标识。 */
    public Set<String> availableKeys() {
        List<String> keys = new ArrayList<>();
        keys.add(L0);
        if (l2 != null) keys.add(L2);
        if (l1 != null) keys.add(L1);
        return Set.copyOf(keys);
    }

    /** 支持的模型标识（无论是否可用）。 */
    public Set<String> supportedKeys() {
        return KEYS;
    }

    /** L1 是否已接入（调用方据此决定要不要起异步臂）。 */
    public boolean llmAvailable() {
        return l1 != null;
    }

    /** 规范化标识；null/空视为默认模型（前端不传时按默认走）。 */
    private String normalize(String key) {
        if (key == null || key.isBlank()) {
            return defaultKey();
        }
        String normalized = key.trim().toUpperCase(Locale.ROOT);
        if (!KEYS.contains(normalized)) {
            throw new UnknownModelException(key, KEYS);
        }
        return normalized;
    }

    // ========== 可用性探测 ==========

    private void probeL2(String modelPathValue, String tokenizerPathValue, double theta) {
        Path modelPath = Path.of(modelPathValue);
        Path tokenizerPath = Path.of(tokenizerPathValue);
        if (!Files.exists(modelPath)) {
            l2UnavailableReason = "模型文件不存在：" + modelPath.toAbsolutePath()
                    + "（运行 ml/export/export_onnx.py 导出后重启）";
            log.info("L2 不可用：{}", l2UnavailableReason);
            return;
        }
        if (!Files.isDirectory(tokenizerPath)) {
            l2UnavailableReason = "tokenizer 目录不存在：" + tokenizerPath.toAbsolutePath();
            log.info("L2 不可用：{}", l2UnavailableReason);
            return;
        }
        try {
            l2 = new L2OnnxSentimentAnalyzer(modelPath, tokenizerPath, theta);
            log.info("L2 已加载：{}（θ={}）", modelPath.toAbsolutePath(), theta);
        } catch (Exception e) {
            l2 = null;
            l2UnavailableReason = "模型加载失败：" + e.getMessage();
            log.warn("L2 不可用：{}", l2UnavailableReason);
        }
    }

    private void probeL1(String apiKey, String endpoint, String model, int timeoutSeconds) {
        if (apiKey == null || apiKey.isBlank()) {
            l1UnavailableReason = "未配置 API Key（环境变量 LLM_API_KEY）";
            log.info("L1 不可用：{}", l1UnavailableReason);
            return;
        }
        if (endpoint == null || endpoint.isBlank()) {
            l1UnavailableReason = "未配置 endpoint（环境变量 LLM_BASE_URL）";
            log.info("L1 不可用：{}", l1UnavailableReason);
            return;
        }
        if (model == null || model.isBlank()) {
            l1UnavailableReason = "未配置模型名（环境变量 LLM_MODEL）";
            log.info("L1 不可用：{}", l1UnavailableReason);
            return;
        }
        try {
            l1 = new L1LlmAnalyzer(apiKey, endpoint, model, java.time.Duration.ofSeconds(timeoutSeconds));
            log.info("L1 已接入：model={}，timeout={}s", model, timeoutSeconds);
        } catch (Exception e) {
            l1 = null;
            l1UnavailableReason = "初始化失败：" + e.getMessage();
            log.warn("L1 不可用：{}", l1UnavailableReason);
        }
    }
}
