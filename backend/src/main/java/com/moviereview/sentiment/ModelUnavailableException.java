package com.moviereview.sentiment;

/**
 * 模型认识，但现在用不了。
 *
 * 这是本设计里最重要的一条边界：请求的模型不可用时**必须报错**，
 * 绝不允许静默换成 L0 顶替——那正是要修的 bug（选了 L2 却拿到 L0 的结果）。
 *
 * 例外：L1 按 spec 是异步兜底臂，不可用时按约定降级并显式标注，
 * 不走这个异常（见 {@link AnalyzerRegistry#l1()} 的用法说明）。
 */
public class ModelUnavailableException extends IllegalStateException {

    public ModelUnavailableException(String key, String reason) {
        super("模型 " + key + " 当前不可用：" + (reason == null ? "原因未知" : reason));
    }
}
