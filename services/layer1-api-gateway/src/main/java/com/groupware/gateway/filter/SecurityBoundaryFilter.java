package com.groupware.gateway.filter;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * [1계층 경계 통제 필터]
 * - 외부에서 들어온 내부 전용 헤더(신원·권한·접속환경)를 전부 제거한다. 하위 서비스는 이 헤더를 신뢰하지 않고
 *   Bearer JWT + ERP 디렉터리로 AuthContext를 만들지만, 이중 방어로 경계에서도 제거한다.
 * - X-Edge-Region / X-Forwarded-For 는 직전 홉이 신뢰 Edge 프록시(groupware.security.trusted-proxies)일 때만 유지한다.
 *   그 외에는 클라이언트가 보낸 X-Forwarded-For 를 버리고, Gateway의 X-Forwarded 필터가 실제 접속 IP를 다시 기록한다.
 */
@Component
public class SecurityBoundaryFilter implements GlobalFilter, Ordered {

    /** 클라이언트가 절대 지정할 수 없는 내부 헤더 */
    private static final Set<String> INTERNAL_HEADERS = Set.of(
        "x-auth-user-id", "x-auth-erp-empno", "x-user-roles", "x-allowed-companies",
        "x-active-dept-id", "x-employment-type", "x-internal-network", "x-client-ip"
    );
    private static final Pattern TRACE_ID = Pattern.compile("^[A-Za-z0-9-]{8,64}$");
    private static final Pattern REGION = Pattern.compile("^[A-Z_]{2,20}$");

    private final List<byte[][]> trustedProxies;

    public SecurityBoundaryFilter(@Value("${groupware.security.trusted-proxies:}") String trustedProxies) {
        this.trustedProxies = parseCidrs(trustedProxies);
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest req = exchange.getRequest();
        String remote = req.getRemoteAddress() != null && req.getRemoteAddress().getAddress() != null
            ? req.getRemoteAddress().getAddress().getHostAddress() : "";
        boolean fromTrustedEdge = isTrusted(remote);

        String traceHeader = req.getHeaders().getFirst("X-Trace-Id");
        String traceId = traceHeader != null && TRACE_ID.matcher(traceHeader).matches()
            ? traceHeader : UUID.randomUUID().toString();
        String edgeRegion = req.getHeaders().getFirst("X-Edge-Region");
        boolean keepRegion = fromTrustedEdge && edgeRegion != null && REGION.matcher(edgeRegion).matches();

        ServerHttpRequest sanitized = req.mutate()
            .headers(h -> {
                new ArrayList<>(h.keySet()).forEach(name -> {
                    String lower = name.toLowerCase(Locale.ROOT);
                    if (INTERNAL_HEADERS.contains(lower) || lower.startsWith("x-auth-")) h.remove(name);
                });
                if (!fromTrustedEdge) {
                    h.remove("X-Forwarded-For");
                    h.remove("Forwarded");
                }
                if (!keepRegion) h.remove("X-Edge-Region");
                h.set("X-Trace-Id", traceId);
            })
            .build();

        return chain.filter(exchange.mutate().request(sanitized).build());
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    private boolean isTrusted(String ip) {
        byte[] addr = toBytes(ip);
        if (addr == null) return false;
        for (byte[][] cidr : trustedProxies) {
            byte[] net = cidr[0];
            int prefix = cidr[1][0] & 0xff;
            if (net.length != addr.length) continue;
            boolean match = true;
            for (int bit = 0; bit < prefix && match; bit++) {
                int mask = 0x80 >>> (bit % 8);
                match = (net[bit / 8] & mask) == (addr[bit / 8] & mask);
            }
            if (match) return true;
        }
        return false;
    }

    private static List<byte[][]> parseCidrs(String csv) {
        List<byte[][]> list = new ArrayList<>();
        if (csv == null) return list;
        for (String raw : csv.split(",")) {
            String entry = raw.trim();
            if (entry.isEmpty()) continue;
            String[] parts = entry.split("/", 2);
            byte[] addr = toBytes(parts[0]);
            if (addr == null) throw new IllegalArgumentException("잘못된 trusted-proxies 값: " + entry);
            int prefix = parts.length == 2 ? Integer.parseInt(parts[1].trim()) : addr.length * 8;
            if (prefix < 0 || prefix > addr.length * 8) throw new IllegalArgumentException("잘못된 CIDR: " + entry);
            list.add(new byte[][]{addr, {(byte) prefix}});
        }
        return list;
    }

    /** IP 리터럴만 허용 (호스트명 DNS 조회 방지) */
    private static byte[] toBytes(String ip) {
        if (ip == null) return null;
        String s = ip.trim();
        if (!(s.matches("^\\d{1,3}(\\.\\d{1,3}){3}$") || (s.contains(":") && s.matches("^[0-9A-Fa-f:.]+$")))) return null;
        try {
            byte[] b = InetAddress.getByName(s).getAddress();
            if (b.length == 16) {
                boolean mapped = true;
                for (int i = 0; i < 10; i++) if (b[i] != 0) mapped = false;
                if (mapped && (b[10] & 0xff) == 0xff && (b[11] & 0xff) == 0xff) {
                    return new byte[]{b[12], b[13], b[14], b[15]};
                }
            }
            return b;
        } catch (Exception e) {
            return null;
        }
    }
}
