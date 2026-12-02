package com.groupware.approval.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;

@Entity
@Table(name = "approval_line_steps")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ApprovalLineStepEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long stepId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "doc_id", nullable = false)
    private ApprovalDocumentEntity document;

    @Column(nullable = false, length = 10) private String companyCode;
    @Column(nullable = false) private int stepOrder;
    @Column(nullable = false, length = 64) private String approverUserId;
    @Column(length = 64) private String actedByUserId; // 대결 시 실제 처리자
    @Column(nullable = false, length = 20) @Builder.Default private String stepType = "APPROVAL";
    @Column(nullable = false) @Builder.Default private int slaTimeoutHours = 24;
    @Column(nullable = false, length = 30) @Builder.Default private String decisionStatus = "PENDING";
    @Column(columnDefinition = "TEXT") private String comment;
    private Instant decidedAtUtc;
}
