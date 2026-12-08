package com.groupware.runtime.approval;

import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;

/**
 * 결재 문서 PDF 본문 (S02): 종이 양식처럼 머리글·문서정보·결재란·구역/열 배치 표로 그린다.
 * - 정의는 문서에 저장된 스냅샷(fieldDefs·formLayout)만 쓴다. layout 이 없는 문서(v1·옛 문서)는 항목을 한 줄씩.
 * - payload 는 호출자가 요청자 단계의 숨김 항목을 이미 뺀 것이어야 한다 (여기서 권한을 다시 보지 않는다).
 * - 한글은 리소스의 나눔고딕(OFL, fonts/NanumGothic-OFL.txt)을 문서에 포함해 쓴다.
 */
final class ApprovalPdfLayout {

    private static final String FONT = "fonts/NanumGothic-Regular.ttf";
    private static volatile byte[] fontBytes;
    private static final Map<String, String> STEP_TYPES = Map.of("APPROVAL", "결재", "AGREEMENT", "합의");
    private static final Map<String, String> STATUS = Map.ofEntries(
        Map.entry("APPROVED", "승인"), Map.entry("REJECTED", "반려"), Map.entry("AGREED", "합의"), Map.entry("DISAGREED", "반대"),
        Map.entry("DELEGATED", "대결"), Map.entry("ARBITRARY_APPROVED", "전결"), Map.entry("PENDING", "대기"), Map.entry("SKIPPED", "생략"),
        Map.entry("IN_PROGRESS", "진행 중"), Map.entry("DRAFT", "임시 저장"));

    private ApprovalPdfLayout() {}

    /** 문서 layout 의 용지 (A4 기본, A4_LANDSCAPE 는 가로) */
    static Rectangle pageSize(JsonNode payload) {
        return "A4_LANDSCAPE".equals(payload.path("formLayout").path("paper").asText()) ? PageSize.A4.rotate() : PageSize.A4;
    }

    static BaseFont font() throws Exception {
        byte[] b = fontBytes;
        if (b == null) {
            try (InputStream in = ApprovalPdfLayout.class.getClassLoader().getResourceAsStream(FONT)) {
                if (in == null) throw new IllegalStateException("한글 글꼴 리소스가 없습니다: " + FONT);
                b = in.readAllBytes();
            }
            fontBytes = b;
        }
        return BaseFont.createFont(FONT, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, true, b, null);
    }

    /**
     * @param doc   doc_no, title, status, security_level, created_at_utc, form_name, drafter_name, dept_name
     * @param steps 결재·합의 단계 (step_type, decision_status, approver_name), 순서대로
     */
    static void write(Document pdf, Map<String, Object> doc, JsonNode payload, List<Map<String, Object>> steps, ObjectMapper om) throws Exception {
        BaseFont bf = font();
        Font heading = new Font(bf, 16, Font.BOLD);
        Font label = new Font(bf, 9, Font.BOLD);
        Font text = new Font(bf, 9);
        JsonNode layout = payload.path("formLayout");
        JsonNode header = layout.path("header");

        Paragraph h = new Paragraph(header.path("title").asText(str(doc.get("form_name"))), heading);
        h.setAlignment(Element.ALIGN_CENTER);
        h.setSpacingAfter(10);
        pdf.add(h);

        // 문서 정보(왼쪽) + 결재란(오른쪽)
        PdfPTable info = new PdfPTable(new float[] {1, 3});
        info.setWidthPercentage(100);
        if (header.path("showDocNo").asBoolean(true)) pair(info, "문서번호", str(doc.get("doc_no")), label, text, 1);
        pair(info, "기안자", str(doc.get("drafter_name")) + (doc.get("dept_name") == null ? "" : " / " + doc.get("dept_name")), label, text, 1);
        pair(info, "기안일", doc.get("created_at_utc") == null ? "-" : String.valueOf(doc.get("created_at_utc")).substring(0, 10), label, text, 1);
        pair(info, "보안등급", str(doc.get("security_level")), label, text, 1);
        pair(info, "상태", STATUS.getOrDefault(str(doc.get("status")), str(doc.get("status"))), label, text, 1);

        PdfPTable top = new PdfPTable(new float[] {1, 1});
        top.setWidthPercentage(100);
        top.addCell(borderless(info));
        List<Map<String, Object>> box = steps.size() > 8 ? steps.subList(0, 8) : steps;
        if (header.path("showApprovalBox").asBoolean(true) && !box.isEmpty()) {
            PdfPTable approval = new PdfPTable(box.size());
            approval.setWidthPercentage(100);
            for (Map<String, Object> s : box) approval.addCell(cell(STEP_TYPES.getOrDefault(str(s.get("step_type")), str(s.get("step_type"))), label, 1, true));
            for (Map<String, Object> s : box) {
                PdfPCell c = cell(str(s.get("approver_name")), text, 1, false);
                c.setMinimumHeight(28);
                c.setVerticalAlignment(Element.ALIGN_MIDDLE);
                approval.addCell(c);
            }
            for (Map<String, Object> s : box) approval.addCell(cell(STATUS.getOrDefault(str(s.get("decision_status")), str(s.get("decision_status"))), text, 1, false));
            top.addCell(borderless(approval));
        } else {
            top.addCell(borderless(new PdfPTable(1)));
        }
        top.setSpacingAfter(10);
        pdf.add(top);

        Map<String, JsonNode> defs = new LinkedHashMap<>();
        for (JsonNode d : payload.path("fieldDefs")) defs.put(d.path("key").asText(), d);
        Map<String, Object> values = payload.path("fields").isObject()
            ? om.convertValue(payload.path("fields"), new TypeReference<Map<String, Object>>() {})
            : Map.of();

        PdfPTable titleRow = new PdfPTable(new float[] {1, 5});
        titleRow.setWidthPercentage(100);
        pair(titleRow, "제목", str(doc.get("title")), label, text, 1);
        titleRow.setSpacingAfter(6);
        pdf.add(titleRow);

        JsonNode sections = layout.path("sections");
        if (sections.isArray() && !sections.isEmpty()) {
            for (JsonNode sec : sections) {
                if (sec.hasNonNull("title")) {
                    Paragraph st = new Paragraph(sec.get("title").asText(), label);
                    st.setSpacingBefore(4);
                    st.setSpacingAfter(2);
                    pdf.add(st);
                }
                int columns = Math.max(1, sec.path("columns").asInt(2));
                // 열 하나 = 이름 칸 1 + 값 칸 3 (span 이면 값 칸이 넓어진다)
                PdfPTable t = new PdfPTable(columns * 4);
                t.setWidthPercentage(100);
                for (JsonNode row : sec.path("rows")) {
                    int used = 0;
                    for (JsonNode c : row) {
                        int span = Math.max(1, c.path("span").asInt(1));
                        JsonNode d = defs.get(c.path("field").asText());
                        if (d == null) {
                            t.addCell(cell("", text, span * 4, false)); // 요청자에게 숨김인 항목은 빈 칸
                        } else {
                            pair(t, d.path("label").asText(), value(d, values), label, text, span * 4 - 1);
                        }
                        used += span;
                    }
                    if (used < columns) t.addCell(cell("", text, (columns - used) * 4, false));
                }
                t.setSpacingAfter(6);
                pdf.add(t);
            }
        } else if (!defs.isEmpty()) {
            PdfPTable t = new PdfPTable(new float[] {1, 5});
            t.setWidthPercentage(100);
            for (JsonNode d : defs.values()) pair(t, d.path("label").asText(), value(d, values), label, text, 1);
            t.setSpacingAfter(6);
            pdf.add(t);
        }

        PdfPTable rest = new PdfPTable(new float[] {1, 5});
        rest.setWidthPercentage(100);
        String content = RichTextSanitizer.plainText(payload.path("content").asText(""));
        if (!content.isBlank()) pair(rest, "내용", content, label, text, 1);
        String opinion = payload.path("opinion").asText("");
        if (!opinion.isBlank()) pair(rest, "기안의견", opinion, label, text, 1);
        if (rest.size() > 0) pdf.add(rest);
    }

    private static String value(JsonNode d, Map<String, Object> values) {
        if ("label".equals(d.path("type").asText())) return d.path("help").asText("");
        String v = ApprovalFormFields.valueText(d, values.get(d.path("key").asText()));
        return v == null ? "" : v;
    }

    private static void pair(PdfPTable t, String name, String value, Font label, Font text, int valueSpan) {
        t.addCell(cell(name, label, 1, true));
        t.addCell(cell(value, text, valueSpan, false));
    }

    private static PdfPCell cell(String s, Font f, int colspan, boolean shaded) {
        PdfPCell c = new PdfPCell(new Phrase(s, f));
        c.setColspan(colspan);
        c.setPadding(4);
        if (shaded) {
            c.setGrayFill(0.92f);
            c.setHorizontalAlignment(Element.ALIGN_CENTER);
        }
        return c;
    }

    private static PdfPCell borderless(PdfPTable inner) {
        PdfPCell c = new PdfPCell(inner);
        c.setBorder(Rectangle.NO_BORDER);
        c.setPadding(0);
        return c;
    }

    private static String str(Object o) {
        return o == null ? "-" : String.valueOf(o);
    }
}
