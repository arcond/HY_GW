package com.groupware.runtime.config;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;

import static org.assertj.core.api.Assertions.assertThat;

/** nginx 뒤 공개 주소(https://…:8443/gw/)에서 온 브라우저 POST 를 CORS 가 막지 않는지. */
class DevCorsConfigTest {

    static class Registry extends CorsRegistry {
        Map<String, CorsConfiguration> configs() { return getCorsConfigurations(); }
    }

    @Test
    void allowsPublicOriginOnlyBesidesLocalDev() {
        DevCorsConfig config = new DevCorsConfig();
        ReflectionTestUtils.setField(config, "frontendUrl", "https://192.168.7.200:8443/gw/");
        Registry registry = new Registry();
        config.addCorsMappings(registry);
        CorsConfiguration bff = registry.configs().get("/bff/**");

        assertThat(bff.checkOrigin("https://192.168.7.200:8443")).isNotNull();
        assertThat(bff.checkOrigin("http://localhost:5173")).isNotNull();
        assertThat(bff.checkOrigin("https://192.168.7.200:9443")).isNull();
        assertThat(bff.checkOrigin("https://evil.example")).isNull();
    }

    @Test
    void originOfDropsPathAndDefaultPort() {
        assertThat(DevCorsConfig.originOf("https://192.168.7.200:8443/gw/")).isEqualTo("https://192.168.7.200:8443");
        assertThat(DevCorsConfig.originOf("http://localhost:5173/")).isEqualTo("http://localhost:5173");
        assertThat(DevCorsConfig.originOf("https://gw.example/")).isEqualTo("https://gw.example");
    }
}
