package com.groupware.authz.web;

import com.groupware.authz.model.AuthContext;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.server.ResponseStatusException;

import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * [click2approve IAccessScopeProvider 패턴 반영]
 * 1계층 Gateway + 2계층 BFF가 주입한 검증 헤더/JWT 클레임을 읽어
 * 3계층 컨트롤러의 AuthContext 파라미터에 자동으로 바인딩합니다.
 * - 인증 헤더가 누락된 직접 우회 호출은 401 Unauthorized로 즉시 차단합니다.
 */
@Component
public class AuthContextArgumentResolver implements HandlerMethodArgumentResolver {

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

        String userId = req.getHeader("X-Auth-User-Id");
        if (userId == null || userId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Gateway/BFF 인증 헤더가 누락되었습니다.");
        }

        String erpEmpNo = defaultIfBlank(req.getHeader("X-Auth-Erp-EmpNo"), userId);
        String activeCompany = defaultIfBlank(req.getHeader("X-Active-Company"), "KR");
        Set<String> allowedCompanies = splitToSet(defaultIfBlank(req.getHeader("X-Allowed-Companies"), activeCompany));
        String activeDept = defaultIfBlank(req.getHeader("X-Active-Dept-Id"), "DEPT-DEFAULT");
        Set<String> roles = splitToSet(defaultIfBlank(req.getHeader("X-User-Roles"), "EMPLOYEE"));
        String employmentType = defaultIfBlank(req.getHeader("X-Employment-Type"), "REGULAR");
        String sourceIp = defaultIfBlank(req.getHeader("X-Client-IP"), req.getRemoteAddr());
        String edgeRegion = defaultIfBlank(req.getHeader("X-Edge-Region"), "KR_HQ");
        boolean internalNet = Boolean.parseBoolean(defaultIfBlank(req.getHeader("X-Internal-Network"), "false"));
        String traceId = defaultIfBlank(req.getHeader("X-Trace-Id"), UUID.randomUUID().toString());

        return new AuthContext(
            userId, erpEmpNo, activeCompany, allowedCompanies, activeDept,
            roles, employmentType, sourceIp, edgeRegion, internalNet, traceId
        );
    }

    private String defaultIfBlank(String val, String fallback) {
        return (val == null || val.isBlank()) ? fallback : val.trim();
    }

    private Set<String> splitToSet(String csv) {
        return Arrays.stream(csv.split(","))
            .map(String::trim)
            .filter(s -> !s.isEmpty())
            .collect(Collectors.toSet());
    }
}
