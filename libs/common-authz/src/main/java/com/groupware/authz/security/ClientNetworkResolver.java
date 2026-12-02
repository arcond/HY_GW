package com.groupware.authz.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 실제 클라이언트 IP / 사내망 여부 / Edge 리전을 서버 측에서 계산한다.
 * - X-Internal-Network, X-Client-IP 같은 클라이언트 제공 값은 사용하지 않는다.
 * - X-Forwarded-For, X-Edge-Region은 직전 홉이 신뢰 프록시(groupware.security.trusted-proxies)일 때만 사용한다.
 *   XFF는 오른쪽부터 신뢰 프록시를 건너뛰고 처음 만나는 주소를 클라이언트로 본다 (왼쪽 값은 위조 가능).
 * - 사내망 판정은 groupware.security.internal-networks CIDR 기준. 미설정 시 모든 접속을 사외망으로 본다.
 */
@Component
public class ClientNetworkResolver {

    public record ClientNetwork(String clientIp, boolean internalNetwork, String edgeRegion) {}

    private static final String DEFAULT_REGION = "KR_HQ";

    private final IpCidrMatcher trustedProxies;
    private final IpCidrMatcher internalNetworks;

    public ClientNetworkResolver(
        @Value("${groupware.security.trusted-proxies:}") String trustedProxies,
        @Value("${groupware.security.internal-networks:}") String internalNetworks
    ) {
        this.trustedProxies = IpCidrMatcher.parse(trustedProxies);
        this.internalNetworks = IpCidrMatcher.parse(internalNetworks);
    }

    public ClientNetwork resolve(HttpServletRequest req) {
        String remote = req.getRemoteAddr();
        String clientIp = remote;
        String edgeRegion = DEFAULT_REGION;

        if (trustedProxies.matches(remote)) {
            String xff = req.getHeader("X-Forwarded-For");
            if (xff != null && !xff.isBlank()) {
                String[] hops = xff.split(",");
                for (int i = hops.length - 1; i >= 0; i--) {
                    String hop = hops[i].trim();
                    if (!IpCidrMatcher.isIpLiteral(hop)) break; // 형식이 깨진 홉 이후는 신뢰하지 않음
                    clientIp = hop;
                    if (!trustedProxies.matches(hop)) break;
                }
            }
            String region = req.getHeader("X-Edge-Region");
            if (region != null && region.matches("^[A-Z_]{2,20}$")) edgeRegion = region;
        }

        return new ClientNetwork(clientIp, internalNetworks.matches(clientIp), edgeRegion);
    }
}
