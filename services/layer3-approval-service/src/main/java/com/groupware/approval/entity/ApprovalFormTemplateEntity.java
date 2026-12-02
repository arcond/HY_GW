package com.groupware.approval.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;

/**
 * [SunghoPaint_Groupware ApprovalTypeVO + approval-work-flow- WorkflowRule 통합 JPA 엔티티]
 * 관리자가 코드 배포 없이 신규 결재 양식, 입력 스키마(JSON), 워크플로우 유형(STANDARD/FAST_TRACK/CRITICAL)과
 * 기본 결재선 SLA 타임아웃을 동적으로 등록합니다.
 */
@Entity
@Table(name = "approval_form_templates")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ApprovalFormTemplateEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long formId;

    @Column(nullable = false) private Long categoryId;
    @Column(nullable = false, length = 10) private String companyCode;
    @Column(nullable = false, length = 50) private String formCode;
    @Column(nullable = false, length = 150) private String formName;
    @Column(nullable = false, length = 30) @Builder.Default private String workflowType = "STANDARD";
    @Column(columnDefinition = "TEXT", nullable = false) private String schemaJson;
    @Column(columnDefinition = "TEXT") private String defaultStepsJson;
    @Column(nullable = false, length = 20) @Builder.Default private String minSecurityLevel = "INTERNAL";
    @Column(nullable = false) @Builder.Default private boolean activeYn = true;
    @Column(nullable = false, length = 64) private String createdBy;
    @Column(nullable = false, updatable = false) @Builder.Default private Instant createdAtUtc = Instant.now();
}
