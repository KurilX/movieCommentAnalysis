package com.moviereview.sentiment;

/**
 * 一个模型的能力描述。
 *
 * 用于"能力查询"场景：前端要据此决定哪个单选按钮可点、默认选中谁。
 * 不可用（unavailable）时必须带 reason，且 reason 要能说明缺什么——
 * 不能只说"不可用"，那和静默降级一样让人无从下手。
 *
 * @param key        模型标识（L0 / L2 / L1）
 * @param name       分析器自称的名字（L0-rule / L2-onnx / L1-llm）
 * @param available  当前是否可用
 * @param reason     不可用原因；可用时为 null
 * @param isDefault  是否为当前默认模型
 */
public record ModelCapability(
        String key,
        String name,
        boolean available,
        String reason,
        boolean isDefault
) {}
