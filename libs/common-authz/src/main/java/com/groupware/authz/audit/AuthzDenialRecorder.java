package com.groupware.authz.audit;

import com.groupware.authz.model.AuthContext;

/**
 * [권한 사전 검사 거부의 영구 기록 훅]
 * {@code @RequireGroupwareAuthz} AOP 사전 검사에서 거부된 요청을 서비스별 저장소(central_audit_logs 등)에 남긴다.
 * - 보안 의도: 거부 시도는 로그 파일뿐 아니라 법인별로 조회 가능한 감사 테이블에도 남아야 한다
 *   (반복 접근 시도 탐지, 법인 관리자의 감사 조회).
 * - 구현체는 업무 트랜잭션과 분리된 트랜잭션으로 기록해야 한다. 거부 직후 예외로 롤백돼도 기록은 남아야 한다.
 * - 구현체가 없는 서비스는 기존처럼 CENTRAL_AUDIT_LOG 로거에만 남는다.
 */
public interface AuthzDenialRecorder {

    /**
     * @param ctx          인증 컨텍스트 (법인 RLS 범위 계산에 사용, null 이 아님)
     * @param serviceName  기록 서비스 이름
     * @param resourceType 애너테이션의 resource
     * @param action       애너테이션의 action
     * @param reasonCode   정책 엔진 거부 사유 코드
     */
    void recordDenial(AuthContext ctx, String serviceName, String resourceType, String action, String reasonCode);
}
