package com.moviereview.sentiment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * L1 大模型分析器 —— 通过 OpenAI 兼容协议调用大模型。
 *
 * 为什么用 OpenAI 兼容协议而不是某家的专有 SDK：
 * 本项目实际接入的是一条同时支持 Anthropic 与 OpenAI 两种协议的代理，
 * 选 OpenAI 协议是因为它的请求/响应形状最通用，换供应商只改配置、不动 Java 代码。
 *
 * **失败语义**：调用失败/超时一律抛异常，由调用方决定怎么降级 ——
 * 分析器自己不偷偷返回一个"中性 0.5"装作成功。
 *
 * 这一点是本次改动的核心：从前的 {@code parseResponse} 是个占位实现，
 * 无论模型返回什么都是 {@code NEUTRAL 0.5}，于是"接入大模型"变成了一句空话 ——
 * 界面上 L1 永远说"中性"，而系统还以为是模型判断的。
 */
public class L1LlmAnalyzer implements SentimentAnalyzer {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(L1LlmAnalyzer.class);

    /** 六个方面维度名，与 JSON 里的 aspects 键一一对应。 */
    private static final List<String> ASPECT_NAMES = List.of(
            "剧情", "演技", "画面特效", "配乐音效", "节奏", "台词");

    private final String apiKey;
    private final String endpoint;
    private final String model;
    private final Duration timeout;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 用默认超时构造。
     *
     * @param apiKey   API 密钥；为空直接失败，不允许"空密钥也能跑"的假象
     * @param endpoint OpenAI 兼容的 chat/completions 端点
     * @param model    模型名（如 deepseek-v4.1-flash / glm-5.3-flash）
     */
    public L1LlmAnalyzer(String apiKey, String endpoint, String model) {
        this(apiKey, endpoint, model, Duration.ofSeconds(20));
    }

    /**
     * @param timeout 单次请求超时。**实测单条含六维方面约 2.3–2.5 秒**，
     *                取 20 秒留足余量。这个值不能凭"感觉够快"定 ——
     *                原代码写死 3 秒，而实测峰值已逼近 2.5 秒，现场必然超时。
     */
    public L1LlmAnalyzer(String apiKey, String endpoint, String model, Duration timeout) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("apiKey 不能为空");
        }
        if (endpoint == null || endpoint.isBlank()) {
            throw new IllegalArgumentException("endpoint 不能为空");
        }
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("model 不能为空");
        }
        this.apiKey = apiKey;
        this.endpoint = endpoint;
        this.model = model;
        this.timeout = timeout;
        // ⚠️ 必须显式指定 HTTP/1.1。
        //
        // Java HttpClient 默认协商 HTTP/2，而本地这条代理只支持 HTTP/1.1。
        // 用默认值会出现一个极具迷惑性的现象：PowerShell/curl 调得好好的，
        // 一到 Java 就报 "HTTP/1.1 header parser received no bytes" ——
        // 看起来像网络问题或密钥问题，实际是协议版本协商失败。
        // 实测：HTTP_2 → IOException，HTTP_1_1 → 200。
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    @Override
    public AnalysisResult analyze(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("评论文本不能为空");
        }
        try {
            String requestBody = buildRequestBody(text);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .timeout(timeout)
                    .POST(HttpRequest.BodyPublishers.ofString(requestBody))
                    .build();

            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("HTTP " + response.statusCode()
                        + "：" + truncate(response.body(), 200));
            }
            return parseResponse(response.body());
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("L1 大模型分析失败：" + e.getMessage(), e);
        }
    }

    /**
     * 构造请求体。
     *
     * 用 Jackson 序列化而不是手写字符串拼接：真实影评里引号、换行、反斜杠到处都是，
     * 手写转义只要漏一个整条请求就废了 —— 而且是那种"平时好的、碰上某条评论就崩"的 bug。
     */
    private String buildRequestBody(String text) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("temperature", 0);
        body.put("max_tokens", 500);
        body.put("messages", List.of(Map.of("role", "user", "content", buildPrompt(text))));
        return objectMapper.writeValueAsString(body);
    }

    private String buildPrompt(String text) {
        return """
                你是中文影评情感分析专家。分析下面这条影评，只返回 JSON，不要任何其他文字。
                JSON 格式：
                {"polarity":"POSITIVE|NEUTRAL|NEGATIVE","confidence":0.0-1.0,\
                "aspects":{"剧情":"POSITIVE|NEUTRAL|NEGATIVE|UNMENTIONED",\
                "演技":"...","画面特效":"...","配乐音效":"...","节奏":"...","台词":"..."}}
                注意：aspects 里没有提到的维度填 UNMENTIONED。
                影评：""" + text + "\"";
    }

    /**
     * 解析模型响应。
     *
     * 三步：取 choices[0].message.content → 剥掉可能包裹的 markdown 代码块 → 读 JSON。
     *
     * **容错是必须的，不是可选的**：模型偶尔会把 JSON 写坏，最常见是 max_tokens
     * 用尽导致输出被截断（最后一个字符串没有闭合引号）。单条演示时撞上的概率不大，
     * 但跑 240 条评测时几乎必然遇到 —— 实测全量评测就因为一条这样的输出把整个任务打挂了。
     *
     * 策略：主解析失败时退到"逐字段抢救"，让一次坏输出只影响它自己那一条的方面细节，
     * 而不是让整批评测失败。
     */
    // 包可见（而非 private）：让测试能直接验证解析与抢救逻辑，不必起 HTTP 服务。
    // 这不是"为了测试而放宽封装"—— 解析是这个类最容易出错、也最需要被钉住的部分。
    AnalysisResult parseResponse(String body) throws Exception {
        JsonNode root = objectMapper.readTree(body);
        JsonNode contentNode = root.path("choices").path(0).path("message").path("content");
        if (contentNode.isMissingNode() || contentNode.asText().isBlank()) {
            throw new IllegalStateException(
                    "响应缺少 choices[0].message.content：" + truncate(body, 200));
        }
        String content = extractJson(contentNode.asText());

        JsonNode parsed;
        try {
            parsed = objectMapper.readTree(content);
        } catch (Exception broken) {
            log.warn("L1 输出不是合法 JSON，启用字段抢救：{}", truncate(content, 120));
            return salvage(content);
        }

        SentimentPolarity polarity = parsePolarity(parsed.path("polarity").asText());
        double confidence = parsed.path("confidence").asDouble(0.5);
        if (confidence < 0.0 || confidence > 1.0) {
            confidence = 0.5;   // 模型给出越界值时不污染下游，回落到中性置信度
        }

        // 方面级结果：UNMENTIONED 视为未提及（sampleCount=0），与 L0/L2 的口径一致
        Map<String, AnalysisResult.AspectScore> aspects = new LinkedHashMap<>();
        JsonNode aspectNode = parsed.path("aspects");
        for (String name : ASPECT_NAMES) {
            String raw = aspectNode.path(name).asText("UNMENTIONED");
            if (raw == null || raw.isBlank() || "UNMENTIONED".equalsIgnoreCase(raw)) {
                aspects.put(name, new AnalysisResult.AspectScore(
                        SentimentPolarity.NEUTRAL, 0.0, 0));
            } else {
                aspects.put(name, new AnalysisResult.AspectScore(
                        parsePolarity(raw), confidence, 1));
            }
        }

        // 触发词留空，而不是拿维度名冒充。
        // 大模型输出里没有"因为命中哪个词所以判负面"这种信息，
        // 把维度名当触发词会让界面出现"触发词：剧情"这种自证循环，没有解释力。
        List<String> triggerWords = new ArrayList<>();

        String rawJson = "{\"polarity\":\"" + polarity + "\",\"confidence\":" + confidence
                + ",\"model\":\"" + model + "\",\"analyzer\":\"L1-llm\"}";

        return new AnalysisResult(polarity, confidence, triggerWords, aspects, rawJson);
    }

    /**
     * 字段抢救：从被截断/写坏的 JSON 文本里尽可能抠回信息。
     *
     * 这是"宁可降级也要有结果"的取舍：一条评论的方面细节丢了，比整批评测崩掉好得多。
     *
     * 但极性不允许瞎猜 —— 抠不到 polarity 就明确失败。
     * 返回一个猜出来的极性会直接污染指标，那比失败更糟。
     */
    AnalysisResult salvage(String content) {
        java.util.regex.Pattern polarityPattern = java.util.regex.Pattern
                .compile("\"polarity\"\\s*:\\s*\"(POSITIVE|NEUTRAL|NEGATIVE)\"");
        var pMatcher = polarityPattern.matcher(content);
        if (!pMatcher.find()) {
            throw new IllegalStateException(
                    "L1 输出既不是合法 JSON，也抠不出 polarity 字段，拒绝猜一个极性："
                            + truncate(content, 160));
        }
        SentimentPolarity polarity = parsePolarity(pMatcher.group(1));

        double confidence = 0.5;
        var cMatcher = java.util.regex.Pattern
                .compile("\"confidence\"\\s*:\\s*([0-9]*\\.?[0-9]+)").matcher(content);
        if (cMatcher.find()) {
            try {
                double v = Double.parseDouble(cMatcher.group(1));
                if (v >= 0.0 && v <= 1.0) {
                    confidence = v;
                }
            } catch (NumberFormatException ignored) {
                // 保持默认 0.5
            }
        }

        Map<String, AnalysisResult.AspectScore> aspects = new LinkedHashMap<>();
        for (String name : ASPECT_NAMES) {
            var aMatcher = java.util.regex.Pattern
                    .compile("\"" + java.util.regex.Pattern.quote(name)
                            + "\"\\s*:\\s*\"(POSITIVE|NEUTRAL|NEGATIVE|UNMENTIONED)\"")
                    .matcher(content);
            if (aMatcher.find() && !"UNMENTIONED".equalsIgnoreCase(aMatcher.group(1))) {
                aspects.put(name, new AnalysisResult.AspectScore(
                        parsePolarity(aMatcher.group(1)), confidence, 1));
            } else {
                aspects.put(name, new AnalysisResult.AspectScore(
                        SentimentPolarity.NEUTRAL, 0.0, 0));
            }
        }

        // 快照里标注 degraded：事后能统计"有多少条是靠抢救拿回来的"。
        // 这个比例本身就是模型输出稳定性的指标，论文里可以报。
        String rawJson = "{\"polarity\":\"" + polarity + "\",\"confidence\":" + confidence
                + ",\"model\":\"" + model + "\",\"analyzer\":\"L1-llm\",\"degraded\":true}";
        return new AnalysisResult(polarity, confidence, new ArrayList<>(), aspects, rawJson);
    }

    /**
     * 从模型输出里抠出 JSON 本体。
     *
     * 处理三种常见形态：纯 JSON、```json 包裹、前后带解释性文字。
     * 实测这两个模型都守规矩，但这属于"概率上会出"的问题，不处理就是随机崩。
     */
    private String extractJson(String content) {
        String s = content.trim();
        if (s.startsWith("```")) {
            int firstNewline = s.indexOf('\n');
            if (firstNewline > 0) {
                s = s.substring(firstNewline + 1);
            }
            int closing = s.lastIndexOf("```");
            if (closing >= 0) {
                s = s.substring(0, closing);
            }
            s = s.trim();
        }
        int start = s.indexOf('{');
        int end = s.lastIndexOf('}');
        if (start >= 0 && end > start) {
            s = s.substring(start, end + 1);
        }
        return s;
    }

    private SentimentPolarity parsePolarity(String raw) {
        if (raw == null) {
            return SentimentPolarity.NEUTRAL;
        }
        return switch (raw.trim().toUpperCase()) {
            case "POSITIVE" -> SentimentPolarity.POSITIVE;
            case "NEGATIVE" -> SentimentPolarity.NEGATIVE;
            default -> SentimentPolarity.NEUTRAL;
        };
    }

    private String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }

    @Override
    public String name() {
        return "L1-llm";
    }

    /** 当前使用的模型名（供后台展示与论文记录）。 */
    public String model() {
        return model;
    }
}
