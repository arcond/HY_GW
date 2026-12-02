package com.groupware.authz.db;

import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Component;

/**
 * [4계층 PostgreSQL 행 수준 보안(RLS) 세션 변수 바인더]
 * - 트랜잭션 시작 시 현재 사용자의 activeCompanyCode를 PostgreSQL 세션 변수에 주입합니다.
 * - 개발자가 실수로 WHERE company_code = ? 조건을 누락해도 DB 엔진 레벨에서 타 법인 행을 차단합니다.
 */
@Component
public class TenantRlsHelper {

    public void applyTenantScope(EntityManager em, String companyCode) {
        if (companyCode == null || !companyCode.matches("^[A-Z]{2,10}$")) {
            throw new IllegalArgumentException("유효하지 않은 법인 코드입니다: " + companyCode);
        }
        em.createNativeQuery("SELECT set_config('app.current_company_code', :code, true)")
            .setParameter("code", companyCode)
            .getSingleResult();
    }
}
