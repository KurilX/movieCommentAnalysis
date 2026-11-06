package com.moviereview.evaluation;

import com.moviereview.sentiment.SentimentPolarity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 测试集加载器测试。
 */
class TestSetLoaderTest {

    private final TestSetLoader loader = new TestSetLoader();

    @TempDir
    Path tempDir;

    private Path writeCsv(String content) throws IOException {
        Path file = tempDir.resolve("test.csv");
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    @Test
    @DisplayName("loadFromCsv - 加载带表头的 CSV")
    void loadFromCsv_withHeader_loadsSamples() throws IOException {
        Path file = writeCsv("""
                id,text,polarity,source
                1,这部电影太好看了,POSITIVE,douban
                2,剧情非常拖沓,NEGATIVE,douban
                3,还行吧,NEUTRAL,douban
                """);
        List<EvalSample> samples = loader.loadFromCsv(file);
        assertEquals(3, samples.size());
        assertEquals(SentimentPolarity.POSITIVE, samples.get(0).goldenPolarity());
        assertEquals(SentimentPolarity.NEGATIVE, samples.get(1).goldenPolarity());
        assertEquals(SentimentPolarity.NEUTRAL, samples.get(2).goldenPolarity());
    }

    @Test
    @DisplayName("loadFromCsv - 无表头时全部加载")
    void loadFromCsv_withoutHeader_loadsAll() throws IOException {
        Path file = writeCsv("""
                1,好,POSITIVE,x
                2,差,NEGATIVE,x
                """);
        List<EvalSample> samples = loader.loadFromCsv(file);
        assertEquals(2, samples.size());
    }

    @Test
    @DisplayName("loadFromCsv - 空行被跳过，但格式错误的行绝不静默丢弃")
    void loadFromCsv_skipsBlankButRejectsMalformed() throws IOException {
        Path file = writeCsv("""
                1,好,POSITIVE,x

                bad,line
                2,差,NEGATIVE,x
                """);
        // 行为变更（2026-11-06）：坏行从"静默跳过"改为"拒绝加载"。
        // 原因：静默丢样会让指标不可复现，而外部看不出任何异常 ——
        // 实测 240 条评测集因正文含逗号被丢掉 11 条（4.6%），
        // 若继续沉默，论文里的数字就是基于一份残缺数据算出来的。
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> loader.loadFromCsv(file));
        assertTrue(e.getMessage().contains("1 行"), "错误信息应说明丢了几行，实际：" + e.getMessage());
    }

    @Test
    @DisplayName("loadFromCsv - 空文件抛 IllegalArgumentException")
    void loadFromCsv_emptyFile_throws() throws IOException {
        Path file = writeCsv("");
        assertThrows(IllegalArgumentException.class, () -> loader.loadFromCsv(file));
    }

    @Test
    @DisplayName("loadFromCsv - 文件不存在抛 IllegalArgumentException")
    void loadFromCsv_fileNotFound_throws() {
        Path file = tempDir.resolve("nonexistent.csv");
        assertThrows(IllegalArgumentException.class, () -> loader.loadFromCsv(file));
    }

    @Test
    @DisplayName("loadFromCsv - null path 抛 IllegalArgumentException")
    void loadFromCsv_nullPath_throws() {
        assertThrows(IllegalArgumentException.class, () -> loader.loadFromCsv(null));
    }

    // ========== CSV 引号处理（2026-11-06 修复） ==========

    @Test
    @DisplayName("双引号包裹的正文含逗号时不被切开（真实影评里全是逗号）")
    void loadFromCsv_quotedTextWithComma_notSplit() throws IOException {
        Path file = writeCsv("""
                id,"this is great, really great",POSITIVE,douban
                """);
        List<EvalSample> samples = loader.loadFromCsv(file);
        assertEquals(1, samples.size(), "正文含逗号不该导致整行被丢");
        assertEquals("this is great, really great", samples.get(0).text());
        assertEquals(SentimentPolarity.POSITIVE, samples.get(0).goldenPolarity());
        assertEquals("douban", samples.get(0).source());
    }

    @Test
    @DisplayName("未加引号且正文含逗号：明确报错，而不是猜一个可能错的切法")
    void loadFromCsv_unquotedTextWithComma_reportsClearly() throws IOException {
        // 这一行是有歧义的：id,剧情紧凑,演技在线,NEGATIVE,x
        // 到底"剧情紧凑,演技在线"是一个字段还是两个？CSV 规范里，
        // 含逗号的字段**必须**加引号。不加就是数据生成方的问题，不能靠猜。
        //
        // 猜错的后果比报错严重得多：如果把极性读成正文碎片，
        // 整行会被当成"格式错误"丢掉，于是样本变少而指标照算。
        Path file = writeCsv("""
                id,剧情紧凑,演技在线,NEGATIVE,x
                """);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> loader.loadFromCsv(file));
        // 错误信息要指向真正的问题（含逗号的字段需要加引号），而不是含糊说"格式错误"
        assertTrue(e.getMessage().contains("引号") || e.getMessage().contains("无法解析"),
                "错误信息要能指导修复，实际：" + e.getMessage());
    }

    @Test
    @DisplayName("字段数多于 4 时按引号规则正确归位（正文含逗号但已加引号）")
    void loadFromCsv_extraCommasInsideQuotes_ok() throws IOException {
        Path file = writeCsv("""
                id,"剧情紧凑,演技在线,节奏明快",POSITIVE,x
                """);
        List<EvalSample> samples = loader.loadFromCsv(file);
        assertEquals(1, samples.size());
        assertEquals("剧情紧凑,演技在线,节奏明快", samples.get(0).text());
    }

    @Test
    @DisplayName("字段内的双写引号还原为一个字面引号")
    void loadFromCsv_escapedQuotes_unescaped() throws IOException {
        // 注意：这里不能用文本块 —— 要测的内容本身就含三个连续双引号，
        // 写进文本块会提前终止字符串字面量。用普通字符串拼接更清楚。
        Path file = writeCsv("id,\"他说\"\"很好看\"\"\",POSITIVE,x\n");
        List<EvalSample> samples = loader.loadFromCsv(file);
        assertEquals(1, samples.size());
        assertEquals("他说\"很好看\"", samples.get(0).text());
    }

    @Test
    @DisplayName("CSV 全量样本数不因正文含逗号而减少（防止静默丢样）")
    void loadFromCsv_sampleCountPreserved() throws IOException {
        Path file = writeCsv("""
                a,"x, y",POSITIVE,s
                b,"p, q",NEUTRAL,s
                c,"m, n",NEGATIVE,s
                """);
        assertEquals(3, loader.loadFromCsv(file).size());
    }
}
