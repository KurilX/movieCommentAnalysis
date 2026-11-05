package com.moviereview.movie;

import com.moviereview.sentiment.AnalyzerRegistry;
import com.moviereview.sentiment.ModelCapability;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 模型能力查询（公开接口）。
 *
 * 为什么必须公开：提交页在登录之前就要渲染三个单选按钮的可用状态，
 * 让它先登录才能知道 L2 能不能点，等于把这个功能藏起来。
 *
 * 返回内容刻意包含 reason —— 只说"不可用"等于没说，
 * 换台机器部署时无从下手。
 */
@RestController
@RequestMapping("/api/models")
@RequiredArgsConstructor
public class ModelCapabilityController {

    private final AnalyzerRegistry analyzerRegistry;

    @GetMapping("/capabilities")
    public ResponseEntity<?> capabilities() {
        List<ModelCapability> caps = analyzerRegistry.capabilities();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("defaultModel", analyzerRegistry.defaultKey());
        body.put("availableModels", analyzerRegistry.availableKeys());
        body.put("models", caps);
        return ResponseEntity.ok(body);
    }
}
