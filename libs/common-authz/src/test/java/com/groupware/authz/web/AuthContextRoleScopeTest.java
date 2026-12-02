package com.groupware.authz.web;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * IdP(Keycloak) 역할의 법인 범위 회귀 테스트.
 * 한 법인의 관리자 역할이 겸직 법인 전환만으로 다른 법인에 적용되면 실패한다.
 */
class AuthContextRoleScopeTest {

    @Test
    void SYSTEM_ADMIN과_EMPLOYEE만_그룹전체에_적용된다() {
        assertThat(AuthContextArgumentResolver.scopedIdpRoles(Set.of("EMPLOYEE", "SYSTEM_ADMIN"), "VN"))
            .containsExactlyInAnyOrder("EMPLOYEE", "SYSTEM_ADMIN");
    }

    @Test
    void 접미사없는_HR_ADMIN과_직책역할은_IdP에서_무시된다() {
        assertThat(AuthContextArgumentResolver.scopedIdpRoles(Set.of("HR_ADMIN", "DEPT_HEAD", "ENTITY_HEAD"), "KR")).isEmpty();
    }

    @Test
    void 법인한정_HR_ADMIN은_해당_법인에서만_인정된다() {
        Set<String> idp = Set.of("HR_ADMIN_KR");
        assertThat(AuthContextArgumentResolver.scopedIdpRoles(idp, "KR")).containsExactly("HR_ADMIN");
        assertThat(AuthContextArgumentResolver.scopedIdpRoles(idp, "VN")).isEmpty();
    }
}
