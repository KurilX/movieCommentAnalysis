package com.moviereview.user;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.List;

/**
 * Spring Security 配置。
 *
 * spec 双角色最小实现：管理员 + 普通用户。
 * - 公开接口：注册、登录、电影列表/详情、静态资源
 * - 需认证：提交评论、收藏
 * - 需管理员：后台管理
 */
@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;

    /**
     * 允许跨域访问的前端源（逗号分隔）。
     *
     * 为什么需要：GitHub Pages 版前端跑在 https://kurilx.github.io，
     * 与后端不同源，浏览器会先发 OPTIONS 预检 —— 不配置这里，预检直接 403，
     * 页面上所有接口都拿不到数据，而服务端日志里只有一行 "Invalid CORS request"。
     *
     * 用配置项而不是硬编码：本机开发（localhost:5173）、服务器版（同源）、
     * Pages 版三个来源要用同一份代码。
     *
     * ⚠️ 不能图省事写 "*"：本项目带 JWT 鉴权，allowCredentials 与 "*" 互斥，
     * 浏览器会拒绝。必须显式列出来源。
     */
    @Value("${app.cors.allowed-origins:http://localhost:5173,http://127.0.0.1:5173}")
    private String allowedOrigins;

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration cfg = new CorsConfiguration();
        cfg.setAllowedOrigins(Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList());
        cfg.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS", "PATCH"));
        cfg.setAllowedHeaders(List.of("*"));
        // 下载 PDF 时要读 Content-Disposition 里的文件名
        cfg.setExposedHeaders(List.of("Content-Disposition"));
        cfg.setAllowCredentials(true);
        cfg.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", cfg);
        return source;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http.cors(cors -> cors.configurationSource(corsConfigurationSource()))
            .csrf(csrf -> csrf.disable())
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .exceptionHandling(ex -> ex
                // 未认证返回 401（Spring Security 默认是 403）
                .authenticationEntryPoint((req, res, e) -> {
                    res.setStatus(401);
                    res.setContentType("application/json;charset=UTF-8");
                    res.getWriter().write("{\"error\":\"未登录\"}");
                })
                // 已认证但无权限返回 403
                .accessDeniedHandler((req, res, e) -> {
                    res.setStatus(403);
                    res.setContentType("application/json;charset=UTF-8");
                    res.getWriter().write("{\"error\":\"无权限\"}");
                })
            )
            .authorizeHttpRequests(auth -> auth
                // 公开接口
                .requestMatchers("/api/auth/register", "/api/auth/login").permitAll()
                .requestMatchers("/api/movies/**").permitAll()
                // 单部影片的分析报告：详情页本身公开，导出就也该公开。
                // 只放行单部（/movies/**），片单报告涉及用户私有片单，必须登录 ——
                // 见下面的 /api/reports/playlists/** 规则（命中 anyRequest 的 authenticated）。
                .requestMatchers("/api/reports/movies/**").permitAll()
                // 观影建议反馈的「读」：详情页要显示「已有 N 人认为这条建议准」，
                // 未登录用户也该看得到。只有投票（POST/DELETE）需要登录 ——
                // 那由 Controller 自己检查 userId，未登录返回 401。
                .requestMatchers(org.springframework.http.HttpMethod.GET, "/api/feedback/**").permitAll()
                // 模型能力查询：提交页登录前就要渲染各模型按钮的可用状态
                .requestMatchers("/api/models/**").permitAll()
                .requestMatchers("/actuator/health").permitAll()
                .requestMatchers("/", "/static/**", "/assets/**", "/*.js", "/*.css", "/*.html").permitAll()
                // 管理员接口
                .requestMatchers("/api/admin/**").hasRole("ADMIN")
                // 其他需要认证
                .anyRequest().authenticated()
            )
            .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
}
