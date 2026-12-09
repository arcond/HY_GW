package com.groupware.runtime.board;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** S04 양식 HTML 가져오기 전용 검증: 확장자·크기·바이너리·파일명·문자 인코딩 */
class AttachmentValidatorFormHtmlTest {

    private static final Charset MS949 = Charset.forName("x-windows-949");
    private static final String KO = "<html><head><title>휴가 신청서</title></head><body>신청자</body></html>";

    private static HttpStatus status(Runnable r) {
        try {
            r.run();
            return HttpStatus.OK;
        } catch (ResponseStatusException e) {
            return HttpStatus.valueOf(e.getStatusCode().value());
        }
    }

    @Test
    void UTF8_BOM_EUC_KR_파일을_읽는다() {
        assertThat(AttachmentValidator.validateFormHtml("a.html", KO.getBytes(StandardCharsets.UTF_8))).contains("휴가 신청서");
        byte[] bom = ("﻿" + KO).getBytes(StandardCharsets.UTF_8);
        assertThat(AttachmentValidator.validateFormHtml("a.htm", bom)).startsWith("<html>");
        // meta 선언이 있는 EUC-KR
        String declared = "<html><head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=euc-kr\"></head><body>결재 양식</body></html>";
        assertThat(AttachmentValidator.validateFormHtml("b.HTML", declared.getBytes(MS949))).contains("결재 양식");
        // 선언 없이 EUC-KR (UTF-8 로 못 읽으면 MS949)
        assertThat(AttachmentValidator.validateFormHtml("c.html", KO.getBytes(MS949))).contains("휴가 신청서");
    }

    @Test
    void 확장자_크기_바이너리_파일명_인코딩_위반은_거부한다() {
        byte[] ok = KO.getBytes(StandardCharsets.UTF_8);
        assertThat(status(() -> AttachmentValidator.validateFormHtml("a.exe", ok))).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(status(() -> AttachmentValidator.validateFormHtml("a.svg", ok))).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(status(() -> AttachmentValidator.validateFormHtml("a.html.exe", ok))).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(status(() -> AttachmentValidator.validateFormHtml("html", ok))).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(status(() -> AttachmentValidator.validateFormHtml("../a.html", ok))).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(status(() -> AttachmentValidator.validateFormHtml("dir\\a.html", ok))).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(status(() -> AttachmentValidator.validateFormHtml("a.html", new byte[0]))).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(status(() -> AttachmentValidator.validateFormHtml("a.html", "<html>\0</html>".getBytes(StandardCharsets.US_ASCII))))
            .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(status(() -> AttachmentValidator.validateFormHtml("a.html", new byte[] {(byte) 0xFF, (byte) 0xFF, 'a'})))
            .isEqualTo(HttpStatus.BAD_REQUEST);
        byte[] big = new byte[AttachmentValidator.MAX_FORM_HTML_BYTES + 1];
        java.util.Arrays.fill(big, (byte) 'a');
        assertThat(status(() -> AttachmentValidator.validateFormHtml("a.html", big))).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
        // 첨부 검증은 여전히 html 을 받지 않는다
        assertThatThrownBy(() -> AttachmentValidator.validate("a.html", ok)).isInstanceOf(ResponseStatusException.class);
    }
}
