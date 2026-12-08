package com.groupware.runtime.approval;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Set;

/**
 * [처리 기한·지연 판정] docs/contracts/work_links_spec.md 3절.
 * 판정은 조회 시 계산하고 저장하지 않는다 (배치 없이 일관성 유지). 경고 비율은 0.8 고정.
 */
final class ApprovalTimeline {

    enum Delay { NONE, ON_TRACK, AT_RISK, OVERDUE }

    static final double WARN_RATIO = 0.8;
    private static final Set<String> CLOSED = Set.of("APPROVED", "REJECTED", "DISCARDED", "DRAFT", "CLOSED", "CANCELLED");

    private ApprovalTimeline() {}

    static Delay delay(String status, Object statusChangedAt, Object dueAt, Instant now) {
        Instant since = toInstant(statusChangedAt);
        Instant due = toInstant(dueAt);
        if (due == null || since == null || CLOSED.contains(status)) return Delay.NONE;
        if (!now.isBefore(due)) return Delay.OVERDUE;
        long warnMillis = (long) (Duration.between(since, due).toMillis() * WARN_RATIO);
        return now.isBefore(since.plusMillis(warnMillis)) ? Delay.ON_TRACK : Delay.AT_RISK;
    }

    /** 현재 상태에 머문 시간(시간, 소수 1자리). 시각이 없으면 null */
    static Double dwellHours(Object statusChangedAt, Instant now) {
        Instant since = toInstant(statusChangedAt);
        if (since == null) return null;
        return Math.round(Duration.between(since, now).toMinutes() / 6.0) / 10.0;
    }

    /** JDBC 가 돌려주는 시각 타입(Timestamp·OffsetDateTime·Instant)을 Instant 로 */
    static Instant toInstant(Object v) {
        if (v instanceof java.sql.Timestamp t) return t.toInstant();
        if (v instanceof OffsetDateTime o) return o.toInstant();
        if (v instanceof Instant i) return i;
        return null;
    }
}
