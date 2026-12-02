package com.groupware.authz.web;

import com.groupware.authz.model.AuthContext;
import com.groupware.authz.security.ClientNetworkResolver;
import com.groupware.authz.security.UserDirectory;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.server.resource.authentication.AbstractOAuth2TokenAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/**
 * [AuthContext 바인딩 — 검증된 인증 주체 + ERP 디렉터리 기반]
 * - 사용자 식별은 Spring Security가 검증한 OIDC 세션(BFF) 또는 Bearer JWT(3계층 서비스)에서만 가져온다.
 *   X-Auth-User-Id, X-User-Roles, X-Allowed-Companies 등 클라이언트가 보낸 신원/권한 헤더는 읽지 않는다.
 * - 법인·부서·직책은 ERP SSOT(UserDirectory)에서 계산하며, 퇴사·미등록 사용자는 403으로 차단한다.
 * - X-Active-Company는 "겸직 법인 선택" 용도로만 읽고, 사용자의 유효 법인 목록에 없으면 403.
 * - 사내망 여부·클라이언트 IP는 ClientNetworkResolver가 서버 측에서 계산한다.
 */
@Component
public class AuthContextArgumentResolver implements HandlerMethodArgumentResolver {

    private static final String DEFAULT_ROLE = "EMPLOYEE";

    private final UserDirectory userDirectory;
    private final ClientNetworkResolver networkResolver;

    public AuthContextArgumentResolver(UserDirectory userDirectory, ClientNetworkResolver networkResolver) {
        this.userDirectory = userDirectory;
        this.networkResolver = networkResolver;
    }

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return AuthContext.class.equals(parameter.getParameterType());
    }

    @Override
    public Object resolveArgument(
        MethodParameter parameter,
        ModelAndViewContainer mavContainer,
        NativeWebRequest webRequest,
        WebDataBinderFactory binderFactory
    ) {
        HttpServletRequest req = webRequest.getNativeRequest(HttpServletRequest.class);
        if (req == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "요청 컨텍스트를 확인할 수 없습니다.");
        }

        Map<String, Object> claims = authenticatedClaims();
        String userId = stringClaim(claims, "preferred_username");
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "인증 토큰에 사용자 식별자가 없습니다.");
        }

        UserDirectory.UserProfile profile = userDirectory.findActiveUser(userId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "ERP에 등록된 재직 사용자가 아닙니다."));

        String requested = req.getHeader("X-Active-Company");
        String activeCompany = (requested == null || requested.isBlank())
            ? profile.primaryCompany()
            : requested.trim().toUpperCase(Locale.ROOT);
        if (!profile.companies().contains(activeCompany)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "겸직 배정되지 않은 법인입니다: " + activeCompany);
        }

        Set<String> roles = new HashSet<>();
        roles.add(DEFAULT_ROLE);
        roles.addAll(scopedIdpRoles(idpRoles(claims), activeCompany));
        // 직책 역할(DEPT_HEAD, ENTITY_HEAD, HR_ADMIN 등)은 ERP 겸직 배정에서 "활성 법인" 것만 부여
        roles.addAll(profile.rolesByCompany().getOrDefault(activeCompany, Set.of()));

        ClientNetworkResolver.ClientNetwork net = networkResolver.resolve(req);
        String traceHeader = req.getHeader("X-Trace-Id");
        String traceId = (traceHeader != null && traceHeader.matches("^[A-Za-z0-9-]{8,64}$"))
            ? traceHeader : UUID.randomUUID().toString();

        return new AuthContext(
            userId,
            profile.erpEmpNo(),
            activeCompany,
            profile.companies(),
            profile.deptByCompany().getOrDefault(activeCompany, "UNASSIGNED"),
            Collections.unmodifiableSet(roles),
            profile.employmentType(),
            net.clientIp(),
            net.edgeRegion(),
            net.internalNetwork(),
            traceId
        );
    }

    /** 인증된 OIDC 사용자(세션) 또는 검증된 JWT의 클레임을 반환한다. 그 외에는 401. */
    private Map<String, Object> authenticatedClaims() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다.");
        }
        if (auth instanceof AbstractOAuth2TokenAuthenticationToken<?> tokenAuth) {
            return tokenAuth.getTokenAttributes();
        }
        if (auth.getPrincipal() instanceof OAuth2AuthenticatedPrincipal principal) {
            return principal.getAttributes();
        }
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "지원하지 않는 인증 방식입니다.");
    }

    /** Keycloak 전역 역할: "roles" 매퍼 클레임 또는 기본 realm_access.roles */
    private Set<String> idpRoles(Map<String, Object> claims) {
        Set<String> roles = new HashSet<>();
        addAll(roles, claims.get("roles"));
        if (claims.get("realm_access") instanceof Map<?, ?> realmAccess) {
            addAll(roles, realmAccess.get("roles"));
        }
        return roles;
    }

    /** IdP 역할 중 법인과 무관하게 전 그룹에 적용되는 역할 (그룹 시스템 관리자) */
    private static final Set<String> GROUP_WIDE_IDP_ROLES = Set.of("EMPLOYEE", "SYSTEM_ADMIN");
    /** 법인 접미사(예: HR_ADMIN_VN)로만 IdP에서 부여할 수 있는 법인 한정 관리자 역할 */
    private static final Set<String> COMPANY_SCOPED_IDP_ROLES = Set.of("HR_ADMIN");

    /**
     * Keycloak 역할을 활성 법인 기준으로 걸러낸다.
     * - 보안 의도: 접미사 없는 HR_ADMIN·DEPT_HEAD 같은 IdP 역할이 모든 법인에 일괄 적용되면
     *   한 법인 관리자가 겸직 법인으로 전환해 다른 법인의 양식·게시판·감사로그를 관리할 수 있다.
     * - SYSTEM_ADMIN/EMPLOYEE만 그룹 전체에 적용한다.
     * - HR_ADMIN은 "HR_ADMIN_{활성법인}" 형태(예: HR_ADMIN_KR)일 때 해당 법인에서만 HR_ADMIN으로 인정한다.
     * - 직책 역할(DEPT_HEAD, ENTITY_HEAD)은 IdP 값을 무시하고 ERP 배정에서만 가져온다.
     */
    static Set<String> scopedIdpRoles(Set<String> idpRoles, String activeCompany) {
        Set<String> result = new HashSet<>();
        for (String role : idpRoles) {
            if (GROUP_WIDE_IDP_ROLES.contains(role)) {
                result.add(role);
                continue;
            }
            for (String scoped : COMPANY_SCOPED_IDP_ROLES) {
                if (role.equals(scoped + "_" + activeCompany)) {
                    result.add(scoped);
                }
            }
        }
        return result;
    }

    private static void addAll(Set<String> target, Object value) {
        if (value instanceof Collection<?> col) {
            col.forEach(v -> { if (v != null) target.add(String.valueOf(v)); });
        }
    }

    private static String stringClaim(Map<String, Object> claims, String name) {
        Object v = claims.get(name);
        return (v instanceof String s && !s.isBlank()) ? s : null;
    }
}
