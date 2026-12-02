package com.groupware.authz.model;

import java.util.List;
import java.util.Set;

/**
 * [공통 인증/속성 컨텍스트]
 * 1계층 Gateway와 2계층 BFF가 검증해 전달한 사용자·겸직법인·직책·접속환경 속성을 캡슐화합니다.
 */
public record AuthContext(
    String userId,
    String erpEmpNo,
    String activeCompanyCode,
    Set<String> allowedCompanies,
    String activeDeptId,
    Set<String> roles,
    String employmentType,
    String sourceIp,
    String edgeRegion,
    boolean internalNetwork,
    String traceId
) {
    public boolean canAccessCompany(String targetCompanyCode) {
        // "ALL"(전사 공통) 리소스의 허용 여부는 행위(action)에 따라 PolicyEvaluator가 판정한다.
        return allowedCompanies != null && allowedCompanies.contains(targetCompanyCode);
    }

    public boolean hasAnyRole(List<String> requiredRoles) {
        if (requiredRoles == null || requiredRoles.isEmpty()) return true;
        return roles != null && requiredRoles.stream().anyMatch(roles::contains);
    }
}
