package com.groupware.authz.outbox;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;

/**
 * [click2approve IEventOutboxRepository 패턴 반영]
 * 도메인 트랜잭션과 동일한 DB 트랜잭션에 이벤트를 저장하여 메일 발송/감사 로그 유실을 방지합니다.
 */
@Entity
@Table(name = "event_outbox")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class EventOutboxEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long outboxId;

    @Column(nullable = false, length = 10)
    private String companyCode;

    @Column(nullable = false, length = 60)
    private String aggregateType;

    @Column(nullable = false, length = 80)
    private String aggregateId;

    @Column(nullable = false, length = 80)
    private String eventType;

    @Column(columnDefinition = "TEXT", nullable = false)
    private String payloadJson;

    @Column(nullable = false)
    @Builder.Default
    private boolean publishedYn = false;

    @Column(nullable = false, updatable = false)
    @Builder.Default
    private Instant createdAtUtc = Instant.now();
}
