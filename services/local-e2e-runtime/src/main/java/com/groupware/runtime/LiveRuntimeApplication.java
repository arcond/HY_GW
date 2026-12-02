package com.groupware.runtime;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;

/**
 * [로컬 E2E 통합 실행 런타임]
 * - Docker Compose(gw-backend)로 기동되어 프론트엔드(/bff/v1/*)의 모든 버튼을
 *   실제 PostgreSQL(RLS + central_audit_logs) 및 Mailpit(SMTP/REST)에 연결합니다.
 * - common-authz의 AuthContextArgumentResolver, EmbeddedHybridPolicyEvaluator, GroupwareAuthzAspect를 그대로 사용합니다.
 */
@SpringBootApplication(
    scanBasePackages = {"com.groupware.runtime", "com.groupware.authz"},
    exclude = {HibernateJpaAutoConfiguration.class}
)
public class LiveRuntimeApplication {
    public static void main(String[] args) {
        SpringApplication.run(LiveRuntimeApplication.class, args);
    }
}
