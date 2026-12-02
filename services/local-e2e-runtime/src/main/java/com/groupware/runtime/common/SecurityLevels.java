package com.groupware.runtime.common;

import com.groupware.authz.model.AuthContext;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Locale;
import java.util.Set;

/**
 * [보안등급 공통 규칙] PUBLIC < INTERNAL < CONFIDENTIAL
 * 결재·게시판이 같은 등급 값과 대외비 열람 조건을 쓰도록 한 곳에 모은다.
 */
public final class SecurityLevels {

    public static final Set<String> VALUES = Set.of("PUBLIC", "INTERNAL", "CONFIDENTIAL");

    private SecurityLevels() {}

    /**
     * 등급 순위. 알 수 없는 값은 호출 측이 정한 unknownRank 로 처리한다
     * (요구 등급은 가장 엄격하게 2, 보유 등급은 가장 약하게 0 — 어느 쪽이든 fail-closed).
     */
    public static int rank(String level, int unknownRank) {
        if (level == null) return unknownRank;
        return switch (level.toUpperCase(Locale.ROOT)) {
            case "PUBLIC" -> 0;
            case "INTERNAL" -> 1;
            case "CONFIDENTIAL" -> 2;
            default -> unknownRank;
        };
    }

    /** 요청 값을 대문자로 정규화하고 허용 값이 아니면 400 (명시적 null 도 거부). */
    public static String requireValid(Object raw) {
        String level = String.valueOf(raw).toUpperCase(Locale.ROOT);
        if (!VALUES.contains(level)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "허용되지 않은 보안등급입니다.");
        }
        return level;
    }

    /** 대외비 열람 환경 조건 (정책 엔진의 ABAC_CONFIDENTIAL_ENV 규칙과 동일): 정규직 + 사내망 */
    public static boolean canViewConfidential(AuthContext ctx) {
        return "REGULAR".equalsIgnoreCase(ctx.employmentType()) && ctx.internalNetwork();
    }
}
