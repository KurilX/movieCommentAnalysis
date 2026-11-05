package com.moviereview.sentiment;

/**
 * 请求了一个不认识的模型标识。
 *
 * 与 {@link ModelUnavailableException} 区分开：
 * 一个是"这个名字我不认识"（调用方写错了），
 * 一个是"这个名字我知道，但现在用不了"（环境没配好）。
 * 两种情况前端该说的话不一样。
 */
public class UnknownModelException extends IllegalArgumentException {

    public UnknownModelException(String requested, java.util.Set<String> supported) {
        super("未知的分析模型: " + requested + "；支持: " + String.join(" / ", supported));
    }
}
