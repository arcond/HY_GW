package com.groupware.runtime.config;

import java.net.URI;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 로컬 Vite 개발 서버(localhost:5173)와 공개 주소의 BFF 호출 허용.
 * 백엔드는 nginx 뒤에서 http 로 요청을 받으므로, 브라우저의 같은 출처(https) POST 도 CORS 요청으로 판정된다.
 * 그래서 공개 주소(frontend-url)의 출처를 명시적으로 허용해야 로그아웃·결재 상신 같은 POST 가 403 이 되지 않는다.
 */
@Configuration
public class DevCorsConfig implements WebMvcConfigurer {

    @Value("${groupware.security.frontend-url:http://localhost:5173/}")
    private String frontendUrl;

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/bff/**")
            .allowedOrigins("http://localhost:5173", "http://127.0.0.1:5173", originOf(frontendUrl))
            .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
            .allowedHeaders("*")
            .allowCredentials(true);
    }

    /** https://host:8443/gw/ → https://host:8443 (브라우저 Origin 헤더 형식) */
    static String originOf(String url) {
        URI u = URI.create(url);
        return u.getScheme() + "://" + u.getHost() + (u.getPort() == -1 ? "" : ":" + u.getPort());
    }
}
