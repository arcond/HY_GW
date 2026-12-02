package com.groupware.approval.service;

import com.groupware.approval.entity.*;
import com.groupware.approval.repository.*;
import com.groupware.authz.db.TenantRlsHelper;
import com.groupware.authz.model.AuthContext;
import com.groupware.authz.outbox.EventOutboxEntity;
import com.groupware.authz.outbox.EventOutboxRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * [전자결재 핵심 트랜잭션 서비스]
 * - 매 트랜잭션 시작 시 TenantRlsHelper.applyTenantScope()로 PostgreSQL RLS 격리를 강제합니다.
 * - 승인/반려/대결/전결 처리 시 ApprovalHistoryEntity 기록 + EventOutboxEntity(메일 알림) 발행을 원자적으로 수행합니다.
 */
@Service
public class ApprovalWorkflowService {

    private final EntityManager em;
    private final TenantRlsHelper rlsHelper;
    private final ApprovalFormTemplateRepository formRepo;
    private final ApprovalDocumentRepository docRepo;
    private final ApprovalHistoryRepository historyRepo;
    private final ApprovalAgencyRepository agencyRepo;
    private final EventOutboxRepository outboxRepo;
    private final ObjectMapper objectMapper;

    private static final Set<String> DECISION_TYPES = Set.of("APPROVE", "REJECT", "DELEGATE", "ARBITRARY");

    public ApprovalWorkflowService(
        EntityManager em, TenantRlsHelper rlsHelper,
        ApprovalFormTemplateRepository formRepo, ApprovalDocumentRepository docRepo,
        ApprovalHistoryRepository historyRepo, ApprovalAgencyRepository agencyRepo,
        EventOutboxRepository outboxRepo, ObjectMapper objectMapper
    ) {
        this.em = em; this.rlsHelper = rlsHelper;
        this.formRepo = formRepo; this.docRepo = docRepo;
        this.historyRepo = historyRepo; this.agencyRepo = agencyRepo;
        this.outboxRepo = outboxRepo;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public ApprovalFormTemplateEntity createFormTemplate(AuthContext ctx, ApprovalFormTemplateEntity template) {
        rlsHelper.applyTenantScope(em, ctx);
        // 엔티티 직접 바인딩 시 기존 행 덮어쓰기(merge) 방지 + 법인은 활성 법인으로 고정
        template.setFormId(null);
        template.setCompanyCode(ctx.activeCompanyCode());
        template.setCreatedBy(ctx.userId());
        template.setCreatedAtUtc(Instant.now());
        return formRepo.save(template);
    }

    @Transactional(readOnly = true)
    public List<ApprovalFormTemplateEntity> listAvailableForms(AuthContext ctx) {
        rlsHelper.applyTenantScope(em, ctx.activeCompanyCode());
        return formRepo.findByActiveYnTrueAndCompanyCodeIn(List.of("ALL", ctx.activeCompanyCode()));
    }

    @Transactional
    public ApprovalDocumentEntity processDecision(AuthContext ctx, Long docId, String decisionType, String comment) {
        rlsHelper.applyTenantScope(em, ctx);
        String action = decisionType == null ? "" : decisionType.trim().toUpperCase(Locale.ROOT);
        if (!DECISION_TYPES.contains(action)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "허용되지 않은 결재 처리 유형입니다.");
        }
        ApprovalDocumentEntity doc = em.find(ApprovalDocumentEntity.class, docId, LockModeType.PESSIMISTIC_WRITE);
        if (doc == null || !ctx.activeCompanyCode().equals(doc.getCompanyCode())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "결재 문서를 찾을 수 없습니다.");
        }
        if (!"IN_PROGRESS".equals(doc.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 처리가 완료된 결재 문서입니다.");
        }

        String prevStatus = doc.getStatus();
        ApprovalLineStepEntity currentStep = doc.getSteps().stream()
            .filter(s -> s.getStepOrder() == doc.getCurrentStepOrder())
            .findFirst()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "현재 결재 단계가 유효하지 않습니다."));
        if (!"PENDING".equals(currentStep.getDecisionStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "현재 결재 단계가 이미 처리되었습니다.");
        }

        // 대결(DELEGATE) 요청 시 JoinWorkGW Agency 패턴에 따라 유효한 위임 기간인지 검증
        boolean isDesignated = currentStep.getApproverUserId().equals(ctx.userId());
        if ("DELEGATE".equals(action) && isDesignated) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "대결 처리는 위임받은 대결자만 할 수 있습니다.");
        }
        if ("ARBITRARY".equals(action) && !isDesignated) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "전결은 지정 결재자 본인만 처리할 수 있습니다.");
        }
        if ("ARBITRARY".equals(action)) {
            String workflowType = formRepo.findById(doc.getFormId()).map(ApprovalFormTemplateEntity::getWorkflowType).orElse("CRITICAL");
            if ("CRITICAL".equals(workflowType)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "이 양식은 전결 처리할 수 없습니다.");
            }
        }
        if (!isDesignated) {
            Instant now = Instant.now();
            boolean validAgency = agencyRepo
                .findFirstByCompanyCodeAndGranterUserIdAndAgencyUserIdAndActiveYnTrueAndValidFromUtcBeforeAndValidToUtcAfter(
                    doc.getCompanyCode(), currentStep.getApproverUserId(), ctx.userId(), now, now
                ).isPresent();
            if (!validAgency) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "지정 결재자 또는 유효한 대결 위임자가 아닙니다.");
            }
            currentStep.setActedByUserId(ctx.userId());
        }

        currentStep.setComment(comment);
        currentStep.setDecidedAtUtc(Instant.now());

        switch (action) {
            case "REJECT" -> {
                currentStep.setDecisionStatus("REJECTED");
                doc.setStatus("REJECTED");
                doc.setCompletedAtUtc(Instant.now());
            }
            case "ARBITRARY" -> {
                currentStep.setDecisionStatus("ARBITRARY_APPROVED");
                doc.setStatus("APPROVED");
                doc.setCompletedAtUtc(Instant.now());
            }
            default -> {
                currentStep.setDecisionStatus(currentStep.getActedByUserId() != null ? "DELEGATED" : "APPROVED");
                if (doc.getCurrentStepOrder() >= doc.getSteps().size()) {
                    doc.setStatus("APPROVED");
                    doc.setCompletedAtUtc(Instant.now());
                } else {
                    doc.setCurrentStepOrder(doc.getCurrentStepOrder() + 1);
                }
            }
        }

        ApprovalDocumentEntity saved = docRepo.save(doc);

        // 1) workflow-approval-system 스타일 상태 전이 불변 이력 저장
        historyRepo.save(ApprovalHistoryEntity.builder()
            .docId(saved.getDocId())
            .companyCode(saved.getCompanyCode())
            .actorUserId(ctx.userId())
            .actionType(action)
            .stepOrder(currentStep.getStepOrder())
            .fromStatus(prevStatus)
            .toStatus(saved.getStatus())
            .comments(comment)
            .build());

        // 2) click2approve + antwork 스타일 트랜잭셔널 Outbox 메일 알림 발행
        outboxRepo.save(EventOutboxEntity.builder()
            .companyCode(saved.getCompanyCode())
            .aggregateType("APPROVAL_DOC")
            .aggregateId(String.valueOf(saved.getDocId()))
            .eventType("APPROVAL_DECISION_MAIL_NOTIFY")
            .payloadJson(toJson(Map.of("docNo", saved.getDocNo(), "status", saved.getStatus())))
            .build());

        return saved;
    }

    private String toJson(Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Outbox payload 직렬화 실패", e);
        }
    }
}
