package com.groupware.approval.service;

import com.groupware.approval.entity.ApprovalDocumentEntity;
import com.groupware.approval.entity.ApprovalLineStepEntity;
import com.groupware.authz.model.AuthContext;
import com.lowagie.text.Document;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.PdfWriter;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.time.Instant;

/**
 * [SunghoPaint_Groupware PDFController 패턴 + 보안 워터마크 적용]
 * - 결재 문서 본문, 결재선 이력, 다운로드 시점(UTC)·출력자 사번 워터마크 헤더를 포함한 PDF 바이트를 생성합니다.
 */
@Service
public class ApprovalPdfExportService {

    public byte[] renderDocumentPdf(ApprovalDocumentEntity doc, AuthContext ctx) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            Document pdf = new Document();
            PdfWriter.getInstance(pdf, baos);
            pdf.open();

            // 보안 워터마크 헤더 (유출 추적용: 보안등급 / 출력자 / 법인 / UTC 시각)
            pdf.add(new Paragraph(String.format(
                "[SECURITY: %s | PRINTED BY: %s (%s) | UTC: %s]",
                doc.getSecurityLevel(), ctx.userId(), ctx.activeCompanyCode(), Instant.now()
            )));
            pdf.add(new Paragraph(" "));
            pdf.add(new Paragraph("Document No: " + doc.getDocNo()));
            pdf.add(new Paragraph("Title: " + doc.getTitle()));
            pdf.add(new Paragraph("Company / Dept: " + doc.getCompanyCode() + " / " + doc.getDeptId()));
            pdf.add(new Paragraph("Drafter: " + doc.getDrafterUserId()));
            pdf.add(new Paragraph("Status: " + doc.getStatus()));
            pdf.add(new Paragraph("Created (UTC): " + doc.getCreatedAtUtc()));
            pdf.add(new Paragraph(" "));
            pdf.add(new Paragraph("--- Approval Line ---"));
            for (ApprovalLineStepEntity step : doc.getSteps()) {
                pdf.add(new Paragraph(String.format(
                    "Step %d [%s] Approver: %s | ActedBy: %s | Decision: %s | UTC: %s",
                    step.getStepOrder(), step.getStepType(), step.getApproverUserId(),
                    step.getActedByUserId() != null ? step.getActedByUserId() : "-",
                    step.getDecisionStatus(), step.getDecidedAtUtc() != null ? step.getDecidedAtUtc() : "-"
                )));
            }
            pdf.add(new Paragraph(" "));
            pdf.add(new Paragraph("--- Payload JSON ---"));
            pdf.add(new Paragraph(doc.getPayloadJson()));

            pdf.close();
            return baos.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("결재 문서 PDF 생성 중 오류가 발생했습니다.", e);
        }
    }
}
