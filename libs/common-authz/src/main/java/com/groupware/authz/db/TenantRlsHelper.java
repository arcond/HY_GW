package com.groupware.authz.db;

import com.groupware.authz.model.AuthContext;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * [4계층 PostgreSQL 행 수준 보안(RLS) 세션 변수 바인더]
 * - 트랜잭션 시작 시 현재 사용자의 activeCompanyCode를 PostgreSQL 세션 변수에 주입합니다.
 * - set_config(..., true)는 트랜잭션 범위이므로 반드시 @Transactional 안에서 호출해야 합니다.
 * - app.allow_global_write는 전사 공통(ALL) 행 쓰기 허용 여부로, SYSTEM_ADMIN에게만 'on'입니다.
 * - RLS가 실제로 적용되려면 앱 DB 계정이 슈퍼유저/BYPASSRLS가 아니어야 합니다 (infra/db/06, 07 참고).
 */
@Component
public class TenantRlsHelper {

    public void applyTenantScope(EntityManager em, AuthContext ctx) {
        apply(em, ctx.activeCompanyCode(), ctx.hasAnyRole(List.of("SYSTEM_ADMIN")));
    }

    public void applyTenantScope(EntityManager em, String companyCode) {
        apply(em, companyCode, false);
    }

    private void apply(EntityManager em, String companyCode, boolean allowGlobalWrite) {
        if (companyCode == null || !companyCode.matches("^[A-Z]{2,10}$")) {
            throw new IllegalArgumentException("유효하지 않은 법인 코드입니다: " + companyCode);
        }
        em.createNativeQuery("SELECT set_config('app.current_company_code', :code, true)")
            .setParameter("code", companyCode)
            .getSingleResult();
        em.createNativeQuery("SELECT set_config('app.allow_global_write', :flag, true)")
            .setParameter("flag", allowGlobalWrite ? "on" : "off")
            .getSingleResult();
    }
}
