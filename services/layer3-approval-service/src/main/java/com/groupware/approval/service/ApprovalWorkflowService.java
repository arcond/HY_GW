package com.groupware.approval.service;

import com.groupware.approval.entity.*;
import com.groupware.approval.repository.*;
import com.groupware.authz.db.TenantRlsHelper;
import com.groupware.authz.model.AuthContext;
import com.groupware.authz.outbox.EventOutboxEntity;
import com.groupware.authz.outbox.EventOutboxRepository;
import jakarta.persistence.EntityManager;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;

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

    public ApprovalWorkflowService(
        EntityManager em, TenantRlsHelper rlsHelper,
        ApprovalFormTemplateRepository formRepo, ApprovalDocumentRepository docRepo,
        ApprovalHistoryRepository historyRepo, ApprovalAgencyRepository agencyRepo,
        EventOutboxRepository outboxRepo
    ) {
        this.em = em; this.rlsHelper = rlsHelper;
        this.formRepo = formRepo; this.docRepo = docRepo;
        this.historyRepo = historyRepo; this.agencyRepo = agencyRepo;
        this.outboxRepo = outboxRepo;
    }

    @Transactional
    public ApprovalFormTemplateEntity createFormTemplate(AuthContext ctx, ApprovalFormTemplateEntity template) {
        rlsHelper.applyTenantScope(em, ctx.activeCompanyCode());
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
        rlsHelper.applyTenantScope(em, ctx.activeCompanyCode());
        ApprovalDocumentEntity doc = docRepo.findById(docId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "결재 문서를 찾을 수 없습니다."));

        String prevStatus = doc.getStatus();
        ApprovalLineStepEntity currentStep = doc.getSteps().stream()
            .filter(s -> s.getStepOrder() == doc.getCurrentStepOrder())
            .findFirst()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "현재 결재 단계가 유효하지 않습니다."));

        // 대결(DELEGATE) 요청 시 JoinWorkGW Agency 패턴에 따라 유효한 위임 기간인지 검증
        if (!currentStep.getApproverUserId().equals(ctx.userId())) {
            Instant now = Instant.now();
            boolean validAgency = agencyRepo
                .findFirstByCompanyCodeAndGranterUserIdAndAgencyUserIdAndActiveYnTrueAndValidFromUtcBeforeAndValidToUtcAfter(
                    ctx.activeCompanyCode(), currentStep.getApproverUserId(), ctx.userId(), now, now
                ).isPresent();
            if (!validAgency) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "지정 결재자 또는 유효한 대결 위임자가 아닙니다.");
            }
            currentStep.setActedByUserId(ctx.userId());
        }

        currentStep.setComment(comment);
        currentStep.setDecidedAtUtc(Instant.now());

        switch (decisionType.toUpperCase()) {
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
            .actionType(decisionType.toUpperCase())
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
            .payloadJson("{"docNo":"" + saved.getDocNo() + "","status":"" + saved.getStatus() + ""}")
            .build());

        return saved;
    }
}
