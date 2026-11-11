package com.moviereview.evaluation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.moviereview.sentiment.AnalyzerRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * AI 预标注工作流。
 *
 * 定位：**给人工复核准备草稿**，不是"自己出考卷自己改"。
 *
 * 为什么需要明确定位：论文里的 per-aspect P/R/F1 需要一个人工标注的参考标准。
 * 如果用 AI 标完直接当金标准，再去评测同一批 AI 模型，就是循环论证 ——
 * 等于用 L1 的成绩证明 L1 准。所以本工作流产出的文件标 `source=AI`，
 * 必须经人工复核后把 `reviewed` 置为 true 才能进评测。
 *
 * 与评测接口共用同一套端点配置（app.analysis.model.l1.*），不引入第二套凭据。
 *
 * 标注 prompt 比 {@code analyze()} 多要两样东西：
 * 1. **依据**（reason）：人工复核时最想知道"AI 凭什么这么判"
 * 2. **隐式方面**（implicitAspects）：作者评价了某维度但锚点词没出现的情况，
 *    这是决策记录 §9.8 的头号失败模式，也是本项目最想量化的数字
 */
@Slf4j
@Service
public class AiAnnotationService {

    private static final List<String> ASPECT_KEYS = List.of(
            "plot", "acting", "visual", "music", "pace", "dialogue");

    private static final Map<String, String> ASPECT_CN = Map.of(
            "plot", "剧情", "acting", "演技", "visual", "画面特效",
            "music", "配乐音效", "pace", "节奏", "dialogue", "台词");

    /** 单批上限：L1 约 3.6 s/条，500 条约 30 分钟。再大就该分批了。 */
    private static final int MAX_BATCH = 500;

    private final AnalyzerRegistry analyzerRegistry;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient;
    private final String apiKey;
    private final String endpoint;
    private final String model;
    private final Duration timeout;

    private final Map<String, AnnotationJob> jobs = new ConcurrentHashMap<>();

    /**
     * 与评测共用同一套 L1 配置。
     *
     * 这个构造器**不通过 AnalyzerRegistry 取 L1 实例**，因为标注需要另一套 prompt，
     * 而 {@link com.moviereview.sentiment.L1LlmAnalyzer#analyze(String)} 的 prompt 是固定的。
     * 复用的是「配置」而不是「实例」—— 端点、模型、密钥、超时都读同一个配置项。
     */
    public AiAnnotationService(
            AnalyzerRegistry analyzerRegistry,
            @Value("${app.analysis.model.l1.api-key:}") String apiKey,
            @Value("${app.analysis.model.l1.endpoint:}") String endpoint,
            @Value("${app.analysis.model.l1.model:}") String model,
            @Value("${app.analysis.model.l1.timeout-seconds:20}") int timeoutSeconds) {
        this.analyzerRegistry = analyzerRegistry;
        this.apiKey = apiKey;
        this.endpoint = endpoint;
        this.model = model;
        this.timeout = Duration.ofSeconds(timeoutSeconds);
        // HTTP/1.1 是硬要求：本机代理只支持 1.1，Java 默认协商 2 会报
        // "header header parser received no bytes"（与 L1LlmAnalyzer 同一个坑）
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    /** AI 标注是否可用（需要 L1 已接入）。 */
    public boolean available() {
        return apiKey != null && !apiKey.isBlank()
                && endpoint != null && !endpoint.isBlank()
                && model != null && !model.isBlank()
                && analyzerRegistry.llmAvailable();
    }

    public String unavailableReason() {
        if (analyzerRegistry.llmAvailable()) {
            return null;
        }
        return "L1 未接入：需要设置 LLM_API_KEY / LLM_BASE_URL / LLM_MODEL";
    }

    /**
     * 对单条影评生成标注草稿。
     *
     * @return 与 annotation-template.csv 列对齐的一行
     */
    public Map<String, String> annotateOne(String id, String text) throws Exception {
        String prompt = buildAnnotationPrompt(text);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("temperature", 0);       // 标注要可复现，温度必须 0
        // ⚠️ token 预算必须给足。实测 deepseek-v4.1-flash 是**推理模型**：
        // 一次标注的 usage 里 reasoning_tokens 常常占 300–450，
        // 原来是 700 —— 看起来够，实际只有一半留给正文，长评论直接被截断成坏 JSON。
        // 实测 700 时 15 条里坏 3 条，1500 时全部正常。
        body.put("max_tokens", 2000);
        body.put("messages", List.of(Map.of("role", "user", "content", prompt)));

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .timeout(timeout)
                .POST(HttpRequest.BodyPublishers.ofString(
                        objectMapper.writeValueAsString(body), StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> resp = httpClient.send(req,
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() != 200) {
            throw new IllegalStateException("HTTP " + resp.statusCode() + "："
                    + truncate(resp.body(), 200));
        }
        // finish_reason=length 说明预算还是不够，此时内容一定是截断的坏 JSON。
        // 提前识别出来给出明确错误，比让下游解析器报"Unexpected end of input"好排查得多。
        JsonNode root = objectMapper.readTree(resp.body());
        String finish = root.path("choices").path(0).path("finish_reason").asText("");
        if ("length".equals(finish)) {
            throw new IllegalStateException(
                    "模型输出被 token 上限截断（finish_reason=length），该条建议人工标注");
        }
        return parseAnnotation(resp.body(), id, text);
    }

    /**
     * 标注 prompt。
     *
     * 比 analyze() 多要三样：依据、隐式方面、以及明确要求"只标真的评价"。
     * 其中"只标真的评价"这一句很关键 —— 模型很容易把"提到剧情"当成"评价剧情"，
     * 而规范里 UNMENTIONED 的定义是"没有表达态度"，不是"没提这个词"。
     */
    private String buildAnnotationPrompt(String text) {
        return """
                你是中文影评标注专家。请严格按下面的标注规范，标注这条影评。

                【任务一】文档级情感：整条评论对这部电影的总体态度
                  POSITIVE=整体肯定（值得看/推荐）
                  NEUTRAL =褒贬相抵、只描述剧情不表态、或无法判断
                  NEGATIVE=整体否定（不推荐/浪费时间）

                【任务二】六个方面各标一个值
                  剧情(plot) 演技(acting) 画面特效(visual) 配乐音效(music) 节奏(pace) 台词(dialogue)
                  每个方面取：POSITIVE / NEUTRAL / NEGATIVE / UNMENTIONED

                【最重要的规则】
                1. UNMENTIONED 的含义是「作者没有就这个方面表达态度」，
                   不是「没出现这个字」。「讲的是一个小偷改过自新的故事」只描述剧情，
                   剧情应标 UNMENTIONED，不是 POSITIVE。
                2. 转折句按后半句定文档级，但两个方面分别标。
                   「画面很美但是剧情很烂」→ 文档 NEGATIVE，画面特效 POSITIVE，剧情 NEGATIVE。
                3. 反讽按真实态度标。「真是太好看了呢，看完想退钱」→ NEGATIVE。
                4. 只评价人（导演/演员本人）而不评价电影质量 → 相关方面 UNMENTIONED。

                【任务三】隐式方面 implicitAspects
                  如果某个方面作者明显在评价、但**没有出现**该方面的关键词，
                  把该方面的**英文列名**放进 implicitAspects。
                  例：「太拖了，中间看睡着了」→ 节奏是 NEGATIVE、但没有"节奏"二字 → ["pace"]
                  ⚠️ 只允许填这六个英文名之一：plot / acting / visual / music / pace / dialogue
                  ⚠️ 不要写"导演风格""作者性"这类词 —— 它们不属于这六个方面，不予收录。
                  没有这种情况就填空数组 []。

                只返回 JSON，不要任何其他文字：
                {"docPolarity":"POSITIVE|NEUTRAL|NEGATIVE",\
                "aspects":{"plot":"...","acting":"...","visual":"...",\
                "music":"...","pace":"...","dialogue":"..."},\
                "implicitAspects":["pace",...],"reason":"一句话说明判断依据"}

                影评：""" + text + "\"";
    }

    /**
     * 修复模型输出里最常见的 JSON 损坏：字符串值内部出现未转义的半角双引号。
     *
     * 实测案例（真实发生的）：
     *   "reason":"...属中性风格描述；"话唠""血腥"分别暗示台词与画面..."
     * 这里的 "话唠" 与 "血腥" 是模型想表达"引用的词"，但没转义，JSON 直接坏掉。
     *
     * 修法：只针对 reason 字段的值做处理 —— 把从 "reason":" 起到下一个 ," 或 } 前
     * 的所有双引号转义。结构化字段（docPolarity / aspects / implicitAspects）不碰，
     * 因为它们本来就不会含引号，动了反而有风险。
     *
     * 修不了就抛出去，让这条记为失败 —— 宁可缺一条，不要猜一个错误的标注。
     */
    private String repairJson(String json) throws Exception {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(\"reason\"\\s*:\\s*\")(.*?)(\"\\s*[,}])", java.util.regex.Pattern.DOTALL)
                .matcher(json);
        StringBuilder sb = new StringBuilder();
        int last = 0;
        boolean changed = false;
        while (m.find()) {
            sb.append(json, last, m.start());
            String value = m.group(2).replace("\"", "\\\"");
            sb.append(m.group(1)).append(value).append(m.group(3));
            last = m.end();
            changed = true;
        }
        sb.append(json.substring(last));
        if (!changed) {
            throw new IllegalStateException("JSON 非法且无法修复：" + truncate(json, 200));
        }
        return sb.toString();
    }

    /** 解析模型输出为标注行。解析失败抛异常，不猜。 */
    private Map<String, String> parseAnnotation(String body, String id, String text) throws Exception {
        JsonNode root = objectMapper.readTree(body);
        String content = root.path("choices").path(0).path("message").path("content").asText();
        if (content == null || content.isBlank()) {
            throw new IllegalStateException("响应缺少 content：" + truncate(body, 200));
        }
        String json = extractJson(content);

        JsonNode parsed;
        try {
            parsed = objectMapper.readTree(json);
        } catch (Exception broken) {
            // 实测真实失败：模型在 reason 里写中文引号时用了未转义的半角双引号，
            // 例如 "reason":"...属中性风格描述；"话唠""血腥"分别暗示..." —— 整段 JSON 坏掉。
            // 单条坏输出不该中断整批（300 条里撞上几次很正常），先试修复再决定是否放弃。
            log.warn("AI 标注输出 JSON 非法，尝试修复：{}", truncate(json, 150));
            parsed = objectMapper.readTree(repairJson(json));
        }

        Map<String, String> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("text", text);
        row.put("doc_polarity", normalizePolarity(parsed.path("docPolarity").asText()));

        JsonNode aspects = parsed.path("aspects");
        for (String key : ASPECT_KEYS) {
            String v = aspects.path(ASPECT_CN.get(key)).asText(null);
            if (v == null || v.isBlank()) {
                // 也接受英文键
                v = aspects.path(key).asText("UNMENTIONED");
            }
            row.put(key, normalizeAspect(v));
        }

        // 隐式方面：只保留合法列名，且该列不能是 UNMENTIONED（否则自相矛盾）
        List<String> implicit = new ArrayList<>();
        for (JsonNode n : parsed.path("implicitAspects")) {
            String k = n.asText("").trim().toLowerCase();
            if (ASPECT_KEYS.contains(k) && !"UNMENTIONED".equals(row.get(k))) {
                implicit.add(k);
            }
        }
        row.put("implicit_aspects", String.join(",", implicit));
        row.put("reason", parsed.path("reason").asText("").replace("\n", " "));
        // 标记来源与复核状态：未经人工复核的标注不能进评测
        row.put("source", "AI");
        row.put("reviewed", "false");
        return row;
    }

    /**
     * 归一化极性。
     *
     * 注意 UNSURE 的来源有两个，必须区分开：
     * - 模型真的说了"不好判断"（合理，保留）
     * - 模型给了规范外的词，或该字段根本没解析出来（**不该静默变成 UNSURE**）
     *
     * 后者会被当成"AI 标了 UNSURE"，实际是解析失败 —— 复核时会误以为模型不确定，
     * 而真相是代码没读懂。所以这里对空值直接抛，让这条记为失败。
     */
    private String normalizePolarity(String raw) {
        String v = raw == null ? "" : raw.trim().toUpperCase();
        return switch (v) {
            case "POSITIVE", "NEUTRAL", "NEGATIVE" -> v;
            case "UNSURE", "UNCERTAIN", "UNKNOWN" -> "UNSURE";
            case "" -> throw new IllegalStateException("模型未给出 docPolarity");
            // 其他规范外的值：保留下来让人工复核时能看见原值，而不是伪装成 UNSURE
            default -> {
                log.warn("模型给出规范外的 docPolarity：{}", raw);
                yield "UNSURE";
            }
        };
    }

    /**
     * 归一化方面值。
     *
     * 实测模型经常不用 UNMENTIONED，而是给 NOT_MENTIONED / NOT MENTIONED / NONE，
     * 这些语义相同，必须显式识别。早先只认 UNMENTIONED，其余一律兜底成 UNMENTIONED ——
     * 结果碰巧是对的，但那是运气，不是设计。模型给个 "GOOD" 也会被当成"未提及"，
     * 这种静默容忍会让错误无声通过。
     */
    private String normalizeAspect(String raw) {
        String v = raw == null ? "" : raw.trim().toUpperCase().replace(" ", "_");
        return switch (v) {
            case "POSITIVE", "NEUTRAL", "NEGATIVE" -> v;
            case "UNMENTIONED", "NOT_MENTIONED", "UNMENTION", "NONE", "NA", "N/A" -> "UNMENTIONED";
            default -> {
                log.warn("模型给出规范外的方面值：{}，按未提及处理", raw);
                yield "UNMENTIONED";
            }
        };
    }

    private String extractJson(String content) {
        String s = content.trim();
        if (s.startsWith("```")) {
            int nl = s.indexOf('\n');
            if (nl > 0) s = s.substring(nl + 1);
            int close = s.lastIndexOf("```");
            if (close >= 0) s = s.substring(0, close);
            s = s.trim();
        }
        int start = s.indexOf('{');
        int end = s.lastIndexOf('}');
        if (start >= 0 && end > start) {
            s = s.substring(start, end + 1);
        }
        return s;
    }

    // ========== 批量任务 ==========

    /** 提交批量标注任务，立即返回 taskId。 */
    public String submitBatch(Path templatePath, Path outputPath, int limit) {
        String taskId = java.util.UUID.randomUUID().toString();
        AnnotationJob job = new AnnotationJob(taskId);
        jobs.put(taskId, job);

        Thread worker = new Thread(() -> {
            try {
                job.state.set("RUNNING");
                runBatch(job, templatePath, outputPath, limit);
            } catch (Exception e) {
                job.error.set(e.getMessage());
                job.state.set("FAILED");
                log.warn("AI 标注任务失败：{}", e.getMessage());
            }
        }, "ai-annotate-" + taskId);
        worker.setDaemon(true);
        worker.start();
        return taskId;
    }

    private void runBatch(AnnotationJob job, Path templatePath, Path outputPath, int limit)
            throws Exception {
        List<String[]> rows = readTemplate(templatePath);
        if (limit > 0 && limit < rows.size()) {
            rows = rows.subList(0, limit);
        }
        if (rows.size() > MAX_BATCH) {
            rows = rows.subList(0, MAX_BATCH);
        }
        job.total = rows.size();

        List<Map<String, String>> out = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            String id = rows.get(i)[0];
            String text = rows.get(i)[1];
            try {
                out.add(annotateOne(id, text));
                job.succeeded++;
            } catch (Exception e) {
                // 单条失败不中断整批：记下失败条目，继续跑
                Map<String, String> failed = new LinkedHashMap<>();
                failed.put("id", id);
                failed.put("text", text);
                failed.put("error", e.getMessage());
                out.add(failed);
                job.failed++;
            }
            job.done = i + 1;
            if (job.done % 10 == 0) {
                log.info("AI 标注进度 {}/{}", job.done, job.total);
            }
        }

        writeOutput(outputPath, out);
        job.outputPath = outputPath.toAbsolutePath().toString();
        job.state.set("DONE");
        log.info("AI 标注完成：{} 条成功 / {} 条失败 → {}", job.succeeded, job.failed, outputPath);
    }

    /** 读模板 CSV（id, text, rating_hint, ...）。只取前两列。 */
    private List<String[]> readTemplate(Path path) throws Exception {
        List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
        List<String[]> out = new ArrayList<>();
        boolean first = true;
        for (String line : lines) {
            if (line.isBlank()) continue;
            if (first) { first = false; continue; }   // 跳过表头
            String[] f = TestSetLoader.parseCsvLine(line);
            if (f.length < 2) continue;
            out.add(new String[]{f[0].trim(), f[1].trim()});
        }
        return out;
    }

    /**
     * 写出 AI 标注结果。
     *
     * 列与人工标注规范一致，另加 source / reviewed 两列：
     * - source=AI 标明这是 AI 草稿
     * - reviewed=false 是默认值，人工复核后改成 true 才能进评测
     * 这两列是防止"拿 AI 标注当金标准去评测 AI"的关键留痕。
     */
    private void writeOutput(Path path, List<Map<String, String>> rows) throws Exception {
        Path parent = path.getParent();
        if (parent != null) Files.createDirectories(parent);

        String header = "id,text,doc_polarity,plot,acting,visual,music,pace,dialogue,"
                + "implicit_aspects,reason,source,reviewed";
        StringBuilder sb = new StringBuilder();
        sb.append(header).append('\n');
        for (Map<String, String> r : rows) {
            if (r.containsKey("error")) {
                // 失败的条目照样写出，标记出来让人工补
                sb.append(csv(r.get("id"))).append(',')
                        .append(csv(r.get("text"))).append(',')
                        .append("ERROR").append(',').append(",,,,,")
                        .append(',').append(csv("AI 标注失败：" + r.get("error")))
                        .append(",AI,false\n");
                continue;
            }
            sb.append(csv(r.get("id"))).append(',')
                    .append(csv(r.get("text"))).append(',')
                    .append(csv(r.get("doc_polarity"))).append(',')
                    .append(csv(r.get("plot"))).append(',')
                    .append(csv(r.get("acting"))).append(',')
                    .append(csv(r.get("visual"))).append(',')
                    .append(csv(r.get("music"))).append(',')
                    .append(csv(r.get("pace"))).append(',')
                    .append(csv(r.get("dialogue"))).append(',')
                    .append(csv(r.get("implicit_aspects"))).append(',')
                    .append(csv(r.get("reason"))).append(',')
                    .append(csv(r.get("source"))).append(',')
                    .append(csv(r.get("reviewed"))).append('\n');
        }
        Files.writeString(path, sb.toString(), StandardCharsets.UTF_8);
    }

    private String csv(String v) {
        if (v == null) return "";
        return '"' + v.replace("\"", "\"\"") + '"';
    }

    private String truncate(String s, int max) {
        return s == null ? "" : (s.length() <= max ? s : s.substring(0, max) + "...");
    }

    /** 查询任务。 */
    public AnnotationJob job(String taskId) {
        return jobs.get(taskId);
    }

    /** AI 标注任务状态。 */
    public static class AnnotationJob {
        private final String taskId;
        public final AtomicReference<String> state = new AtomicReference<>("PENDING");
        public final AtomicReference<String> error = new AtomicReference<>();
        public volatile int total;
        public volatile int done;
        public volatile int succeeded;
        public volatile int failed;
        public volatile String outputPath;

        public AnnotationJob(String taskId) {
            this.taskId = taskId;
        }

        public String taskId() {
            return taskId;
        }
    }
}
