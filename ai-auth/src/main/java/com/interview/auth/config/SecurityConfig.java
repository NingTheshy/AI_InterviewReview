package com.interview.auth.config;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import java.util.Arrays;

/**
 * Spring Security 配置
 * <p>
 * 配置无状态认证（JWT）、跨域、密码编码器和 URL 访问权限。
 * </p>
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final Environment environment;

    @Value("${interview.security.allowed-origins:http://localhost:3000,http://localhost:5173}")
    private String allowedOrigins;

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowCredentials(true);
        config.setAllowedOrigins(Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(origin -> !origin.isEmpty())
                .toList());
        config.addAllowedHeader("*");
        config.addAllowedMethod("*");
        config.addExposedHeader("Retry-After");
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }

    /**
     * 配置公开资源白名单，其余请求统一认证；具体功能权限由方法授权继续判定。
     */
    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        // 1. 使用 JWT 无状态认证，不依赖服务器会话恢复登录；具体权限由方法授权继续判断。
        http
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session
                        .sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> {
                    // 文件的初始 REQUEST 仍需正常授权；流式写出后的内部再次分发不重复触发认证。
                    auth.requestMatchers(this::isFileRedispatch).permitAll();
                    auth.requestMatchers("/auth/login", "/auth/register", "/auth/send-code").permitAll();
                    // 2. 只公开面经及评论的读取接口，发布、回复和其他业务请求仍须认证授权。
                    auth.requestMatchers(HttpMethod.GET,
                            "/experiences", "/experiences/{id}",
                            "/experiences/{id}/comments",
                            "/experiences/{id}/comments/{parentId}/replies").permitAll();
                    auth.requestMatchers(HttpMethod.GET, "/asr-files/**").permitAll();
                    auth.requestMatchers(HttpMethod.GET, "/avatars/**").permitAll();
                    auth.requestMatchers("/favicon.ico").permitAll();
                    if (Arrays.stream(environment.getActiveProfiles()).noneMatch("prod"::equalsIgnoreCase)) {
                        auth.requestMatchers("/doc.html", "/swagger-ui/**", "/v3/api-docs/**", "/webjars/**")
                                .permitAll();
                    }
                    auth.requestMatchers("/druid/**").hasAuthority("system:monitor:read");
                    // 3. 采用公开白名单，其余路径默认要求登录，避免新增接口意外成为匿名入口。
                    auth.anyRequest().authenticated();
                })
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((request, response, authException) -> {
                            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                            response.setContentType("application/json;charset=UTF-8");
                            response.getWriter().write("{\"code\":401,\"message\":\"未认证，请先登录\"}");
                        })
                        .accessDeniedHandler((request, response, accessDeniedException) -> {
                            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                            response.setContentType("application/json;charset=UTF-8");
                            response.getWriter().write("{\"code\":403,\"message\":\"无权限访问\"}");
                        }))
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    /**
     * 只放行文件请求的内部异步或错误分发；初次访问仍执行正常授权，避免响应提交后二次认证。
     */
    private boolean isFileRedispatch(HttpServletRequest request) {
        // 先限定内部异步或错误分发，再核对原始文件路径；普通首次访问不能走该放行分支。
        DispatcherType type = request.getDispatcherType();
        if (type != DispatcherType.ASYNC && type != DispatcherType.ERROR) return false;
        Object original = type == DispatcherType.ERROR
                ? request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI) : request.getRequestURI();
        if (!(original instanceof String path)) return false;
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && path.startsWith(contextPath)) {
            path = path.substring(contextPath.length());
        }
        return path.startsWith("/files/") || path.startsWith("/asr-files/")
                || path.matches("/admin/interviews/\\d+/audio");
    }
}
