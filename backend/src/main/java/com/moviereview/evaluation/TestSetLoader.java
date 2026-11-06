package com.moviereview.evaluation;

import com.moviereview.sentiment.SentimentPolarity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 测试集加载器。
 *
 * 支持 CSV 格式：`id,text,polarity,source`
 * - polarity 取值：POSITIVE / NEUTRAL / NEGATIVE（不区分大小写）
 * - 跳过空行与首行表头（若首行 polarity 不是合法枚举值则视为表头）
 *
 * 论文实验章节的所有对比表都基于由此加载的测试集。
 */
public class TestSetLoader {

    /**
     * 从 CSV 文件加载测试集。
     *
     * @param path CSV 文件路径
     * @return 样本列表
     * @throws IOException              文件读取失败
     * @throws IllegalArgumentException 文件为空或格式错误
     */
    public List<EvalSample> loadFromCsv(Path path) throws IOException {
        if (path == null) {
            throw new IllegalArgumentException("path 不能为空");
        }
        if (!Files.exists(path)) {
            throw new IllegalArgumentException("文件不存在: " + path);
        }

        List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
        List<EvalSample> samples = new ArrayList<>();
        List<String> dropped = new ArrayList<>();

        boolean firstDataLine = true;
        for (String line : lines) {
            if (line.isBlank()) {
                continue;
            }
            String[] parts = parseCsvLine(line);
            if (parts.length < 3) {
                dropped.add(line);
                continue;
            }
            String id = parts[0].trim();
            String text = parts[1].trim();
            String polarityStr = parts[2].trim();
            String source = parts.length > 3 ? parts[3].trim() : "csv";

            SentimentPolarity polarity;
            try {
                polarity = SentimentPolarity.valueOf(polarityStr.toUpperCase());
            } catch (IllegalArgumentException e) {
                // 只有**第一行**才可能被当作表头跳过。
                //
                // 从前这里对所有行都 skip，于是"含逗号的正文没加引号"这类行
                // （字段切错位 → 极性位置是个正文碎片）会被当成表头，
                // 安静地消失：既不计入 dropped，也不报错，样本数悄悄变少。
                // 那是比报错更难发现的问题 —— 指标照算，只是算在更少的数据上。
                if (firstDataLine && looksLikeHeader(parts)) {
                    firstDataLine = false;
                    continue;
                }
                dropped.add(line);
                continue;
            }
            firstDataLine = false;

            if (id.isEmpty() || text.isEmpty()) {
                dropped.add(line);
                continue;
            }

            samples.add(new EvalSample(id, text, polarity, source));
        }

        // 静默丢数据是评测里最不能接受的错误：样本少了，指标就不可复现，
        // 而外部看不出任何异常。这里把丢弃的行数打进异常，至少让人知道对不上。
        if (!dropped.isEmpty()) {
            throw new IllegalArgumentException("CSV 中有 " + dropped.size()
                    + " 行无法解析（字段数不足，或 id/text 为空，或含逗号的正文没有加引号）。"
                    + "拒绝在样本不完整的情况下评测。首个问题行：" + truncate(dropped.get(0)));
        }

        if (samples.isEmpty()) {
            throw new IllegalArgumentException("CSV 中没有有效样本: " + path);
        }
        return samples;
    }

    /**
     * 解析一行 CSV，正确处理双引号包裹的字段。
     *
     * 原来的实现是 {@code line.split(",", 4)} —— 一遇到"评论正文里有逗号"就切错位：
     * {@code id,"this is great, really",POSITIVE,douban} 会被切成
     * {@code id} / {@code "this is great} / {@code  really"} ……
     * 第三段变成正文碎片而不是极性，于是整行被判成"格式错误"静默丢弃。
     * 实测 240 条评测集里因此丢了 11 条（4.6%）。
     *
     * 规则（RFC 4180 的够用子集）：
     * - 字段可被双引号包裹，包裹内的逗号不当分隔符
     * - 包裹内的 "" 表示一个字面双引号
     */
    static String[] parseCsvLine(String line) {
        List<String> fields = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuotes = false;
        int i = 0;
        while (i < line.length()) {
            char c = line.charAt(i);
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        cur.append('"');
                        i += 2;
                        continue;
                    }
                    inQuotes = false;
                    i++;
                    continue;
                }
                cur.append(c);
                i++;
                continue;
            }
            if (c == '"') {
                inQuotes = true;
                i++;
                continue;
            }
            if (c == ',') {
                fields.add(cur.toString());
                cur.setLength(0);
                i++;
                continue;
            }
            cur.append(c);
            i++;
        }
        fields.add(cur.toString());
        return fields.toArray(new String[0]);
    }

    private static String truncate(String s) {
        return s.length() <= 120 ? s : s.substring(0, 120) + "...";
    }

    /**
     * 判断第一行是不是表头。
     *
     * 只认 id/text/polarity/source 这几个字面量，而不是"极性字段解析不了就当表头"——
     * 后者会把格式错误的真实数据行也吞掉，样本数悄悄变少而外部毫无察觉。
     */
    private static boolean looksLikeHeader(String[] parts) {
        String first = parts[0].trim().toLowerCase();
        String second = parts.length > 1 ? parts[1].trim().toLowerCase() : "";
        return "id".equals(first) && ("text".equals(second) || "评论".equals(second));
    }
}
