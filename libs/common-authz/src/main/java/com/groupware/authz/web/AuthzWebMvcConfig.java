package com.groupware.authz.web;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;

/**
 * AuthContextArgumentResolver를 모든 3계층 Spring MVC 서비스에 자동 등록합니다.
 */
@Configuration
public class AuthzWebMvcConfig implements WebMvcConfigurer {

    private final AuthContextArgumentResolver resolver;

    public AuthzWebMvcConfig(AuthContextArgumentResolver resolver) {
        this.resolver = resolver;
    }

    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(resolver);
    }
}
