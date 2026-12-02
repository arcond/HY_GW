package com.groupware.gateway.filter;

import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import java.util.UUID;

/**
 * [1계층 경계 통제 필터]
 * 외부 클라이언트가 보낸 위조 내부 헤더(X-Auth-*, X-Internal-Network)를 제거하고,
 * Gateway가 신뢰하는 값(Trace-ID, 실제 IP, 사내망 여부, Edge 리전)만 하위 계층으로 주입합니다.
 */
@Component
public class SecurityBoundaryFilter implements GlobalFilter, Ordered {
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest req = exchange.getRequest();
        String traceId = req.getHeaders().getFirst("X-Trace-Id");
        if (traceId == null || traceId.isBlank()) traceId = UUID.randomUUID().toString();

        String clientIp = req.getHeaders().getFirst("X-Forwarded-For");
        if (clientIp != null && !clientIp.isBlank()) clientIp = clientIp.split(",")[0].trim();
        else clientIp = req.getRemoteAddress() != null ? req.getRemoteAddress().getAddress().getHostAddress() : "0.0.0.0";

        boolean internalNet = clientIp.startsWith("10.") || clientIp.startsWith("192.168.") || clientIp.equals("127.0.0.1");
        String edgeRegion = req.getHeaders().getFirst("X-Edge-Region");
        if (edgeRegion == null || edgeRegion.isBlank()) edgeRegion = "KR_HQ";

        ServerHttpRequest sanitized = req.mutate()
            .headers(h -> {
                // 클라이언트의 임의 권한 헤더 위조 방지
                h.remove("X-Auth-User-Id");
                h.remove("X-User-Roles");
                h.remove("X-Allowed-Companies");
            })
            .header("X-Trace-Id", traceId)
            .header("X-Client-IP", clientIp)
            .header("X-Internal-Network", String.valueOf(internalNet))
            .header("X-Edge-Region", edgeRegion)
            .build();

        return chain.filter(exchange.mutate().request(sanitized).build());
    }
    @Override public int getOrder() { return Ordered.HIGHEST_PRECEDENCE; }
}
