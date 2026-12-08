package com.groupware.runtime.approval;

import org.junit.jupiter.api.Test;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

/** [처리 기한·지연 판정] 경고 비율 0.8, 닫힌 상태·기한 없음은 NONE */
class ApprovalTimelineTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant DUE = T0.plus(Duration.ofHours(10));

    @Test
    void 기한_대비_경과_비율로_판정한다() {
        assertThat(ApprovalTimeline.delay("IN_PROGRESS", Timestamp.from(T0), Timestamp.from(DUE), T0.plus(Duration.ofHours(7))))
            .isEqualTo(ApprovalTimeline.Delay.ON_TRACK);
        assertThat(ApprovalTimeline.delay("IN_PROGRESS", Timestamp.from(T0), Timestamp.from(DUE), T0.plus(Duration.ofHours(8))))
            .isEqualTo(ApprovalTimeline.Delay.AT_RISK);
        assertThat(ApprovalTimeline.delay("IN_PROGRESS", T0.atOffset(ZoneOffset.UTC), DUE.atOffset(ZoneOffset.UTC), DUE))
            .isEqualTo(ApprovalTimeline.Delay.OVERDUE);
    }

    @Test
    void 닫힌_상태나_기한이_없으면_NONE() {
        assertThat(ApprovalTimeline.delay("APPROVED", T0, DUE, DUE.plusSeconds(1))).isEqualTo(ApprovalTimeline.Delay.NONE);
        assertThat(ApprovalTimeline.delay("DRAFT", T0, DUE, DUE.plusSeconds(1))).isEqualTo(ApprovalTimeline.Delay.NONE);
        assertThat(ApprovalTimeline.delay("IN_PROGRESS", T0, null, DUE)).isEqualTo(ApprovalTimeline.Delay.NONE);
        assertThat(ApprovalTimeline.delay("IN_PROGRESS", "not-a-time", DUE, DUE)).isEqualTo(ApprovalTimeline.Delay.NONE);
    }

    @Test
    void 체류시간은_소수_1자리_시간() {
        assertThat(ApprovalTimeline.dwellHours(Timestamp.from(T0), T0.plus(Duration.ofMinutes(90)))).isEqualTo(1.5);
        assertThat(ApprovalTimeline.dwellHours(null, T0)).isNull();
    }
}
