package com.moviereview.report;

/**
 * PDF 报告生成失败。
 *
 * 单独一个异常类型而不是直接抛 RuntimeException：
 * Controller 需要把它映射成 500 并回传「可读的原因」（缺字体、排版异常），
 * 而不是让浏览器收到一个空的 200 —— 那会下载到一个 0 字节的 .pdf。
 */
public class ReportGenerationException extends RuntimeException {

    public ReportGenerationException(String message) {
        super(message);
    }

    public ReportGenerationException(String message, Throwable cause) {
        super(message, cause);
    }
}
