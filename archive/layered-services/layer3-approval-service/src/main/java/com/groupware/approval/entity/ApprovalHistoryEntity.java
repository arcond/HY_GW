package com.groupware.approval.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;

/**
 * [workflow-approval-system ApprovalHistory 패턴 통합]
 * 결재 문서의 모든 상태 전이(fromStatus -> toStatus)를 UTC 기준으로 불변 기록합니다.
 */
@Entity
@Table(name = "approval_histories")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ApprovalHistoryEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long historyId;

    @Column(nullable = false) private Long docId;
    @Column(nullable = false, length = 10) private String companyCode;
    @Column(nullable = false, length = 64) private String actorUserId;
    @Column(nullable = false, length = 30) private String actionType;
    @Column(nullable = false) private int stepOrder;
    @Column(nullable = false, length = 30) private String fromStatus;
    @Column(nullable = false, length = 30) private String toStatus;
    @Column(columnDefinition = "TEXT") private String comments;
    @Column(nullable = false, updatable = false) @Builder.Default private Instant occurredAtUtc = Instant.now();
}
