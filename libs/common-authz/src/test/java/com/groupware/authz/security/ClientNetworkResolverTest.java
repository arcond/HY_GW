package com.groupware.authz.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 클라이언트 IP·사내망 판정 회귀 테스트.
 * 신뢰하지 않는 홉의 X-Forwarded-For / X-Edge-Region 위조로 사내망 권한을 얻을 수 없어야 한다.
 */
class ClientNetworkResolverTest {

    private final ClientNetworkResolver resolver = new ClientNetworkResolver("172.20.0.0/16", "10.0.0.0/8");

    private static MockHttpServletRequest req(String remote, String xff, String region) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.setRemoteAddr(remote);
        if (xff != null) r.addHeader("X-Forwarded-For", xff);
        if (region != null) r.addHeader("X-Edge-Region", region);
        r.addHeader("X-Internal-Network", "true"); // 클라이언트 주장 값은 무시돼야 한다
        return r;
    }

    @Test
    void 신뢰프록시가_아니면_XFF와_리전헤더를_무시한다() {
        ClientNetworkResolver.ClientNetwork n = resolver.resolve(req("203.0.113.5", "10.1.1.1", "CN_EDGE"));
        assertThat(n.clientIp()).isEqualTo("203.0.113.5");
        assertThat(n.internalNetwork()).isFalse();
        assertThat(n.edgeRegion()).isEqualTo("KR_HQ");
    }

    @Test
    void 신뢰프록시_뒤에서는_오른쪽부터_첫_비신뢰_주소를_클라이언트로_본다() {
        // 왼쪽 10.1.1.1은 클라이언트가 위조한 값, 실제 클라이언트는 203.0.113.9
        ClientNetworkResolver.ClientNetwork n = resolver.resolve(req("172.20.0.2", "10.1.1.1, 203.0.113.9", "CN_EDGE"));
        assertThat(n.clientIp()).isEqualTo("203.0.113.9");
        assertThat(n.internalNetwork()).isFalse();
        assertThat(n.edgeRegion()).isEqualTo("CN_EDGE");
    }

    @Test
    void 신뢰프록시_뒤의_사내망_주소는_사내망으로_인정한다() {
        assertThat(resolver.resolve(req("172.20.0.2", "10.20.30.40", null)).internalNetwork()).isTrue();
    }

    @Test
    void 형식이_깨진_홉_이후는_신뢰하지_않는다() {
        ClientNetworkResolver.ClientNetwork n = resolver.resolve(req("172.20.0.2", "10.1.1.1, evil.example", null));
        assertThat(n.clientIp()).isEqualTo("172.20.0.2");
    }

    @Test
    void CIDR_매칭과_잘못된_설정값() {
        IpCidrMatcher m = IpCidrMatcher.parse("10.0.0.0/8, 192.168.1.10");
        assertThat(m.matches("10.255.0.1")).isTrue();
        assertThat(m.matches("::ffff:10.0.0.1")).isTrue();
        assertThat(m.matches("192.168.1.11")).isFalse();
        assertThat(m.matches("localhost")).isFalse(); // 호스트명은 DNS 조회 없이 거부
        assertThatThrownBy(() -> IpCidrMatcher.parse("10.0.0.0/33")).isInstanceOf(IllegalArgumentException.class);
    }
}
