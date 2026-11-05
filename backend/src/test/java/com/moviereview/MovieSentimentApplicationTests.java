package com.moviereview;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * 上下文加载冒烟测试。
 *
 * ⚠️ 必须带 {@code @ActiveProfiles("test")}：否则会去连生产 MySQL，
 * 没开库时直接 CommunicationsException —— 那测的是"你的 MySQL 开着没"，
 * 不是"上下文能不能加载"。
 */
@SpringBootTest
@ActiveProfiles("test")
class MovieSentimentApplicationTests {
    @Test
    void contextLoads() {
    }
}
