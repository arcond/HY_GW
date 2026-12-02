package com.groupware.authz.security;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * ERP SSOT 사용자 디렉터리.
 * 법인·부서·직책 권한은 IdP 토큰이나 요청 헤더가 아니라 이 디렉터리(erp_users / user_dept_assignments)에서 계산한다.
 */
public interface UserDirectory {

    /** 재직(ACTIVE) 사용자만 반환한다. 퇴사·미등록 사용자는 빈 값. */
    Optional<UserProfile> findActiveUser(String userId);

    record UserProfile(
        String userId,
        String erpEmpNo,
        String primaryCompany,
        String employmentType,
        Set<String> companies,                 // 유효한 겸직 법인 + 주 법인
        Map<String, String> deptByCompany,     // 법인별 대표 부서
        Map<String, Set<String>> rolesByCompany // 법인별 직책 역할 (DEPT_HEAD, ENTITY_HEAD 등)
    ) {}
}
