package com.groupware.approval.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * [workflow-approval-system Workflow + JoinWorkGW ApprovalVO 통합 JPA 엔티티]
 * PostgreSQL RLS 정책(tenant_rls_approval_documents)이 적용되는 핵심 테이블입니다.
 */
@Entity
@Table(name = "approval_documents")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ApprovalDocumentEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long docId;

    @Column(nullable = false, unique = true, length = 60) private String docNo;
    @Column(nullable = false, length = 10) private String companyCode;
    @Column(nullable = false, length = 64) private String deptId;
    @Column(nullable = false) private Long formId;
    @Column(nullable = false, length = 64) private String drafterUserId;
    @Column(nullable = false, length = 255) private String title;
    @Column(columnDefinition = "TEXT", nullable = false) private String payloadJson;
    @Column(nullable = false, length = 20) @Builder.Default private String securityLevel = "INTERNAL";
    @Column(nullable = false, length = 30) @Builder.Default private String status = "IN_PROGRESS";
    @Column(nullable = false) @Builder.Default private int currentStepOrder = 1;
    @Column(nullable = false, updatable = false) @Builder.Default private Instant createdAtUtc = Instant.now();
    private Instant completedAtUtc;

    @OneToMany(mappedBy = "document", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("stepOrder ASC")
    @Builder.Default
    private List<ApprovalLineStepEntity> steps = new ArrayList<>();
}
