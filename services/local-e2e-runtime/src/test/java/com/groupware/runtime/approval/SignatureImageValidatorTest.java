package com.groupware.runtime.approval;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 전자서명 이미지 검증 단위 테스트.
 * 결재 화면이 저장값을 <img src>로 그대로 쓰므로, 형식 우회·빈 서명·과대 이미지가 다시 허용되면 실패한다.
 */
public class SignatureImageValidatorTest {

    public static String dataUrl(String mime, byte[] bytes) {
        return "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(bytes);
    }

    /** 서명처럼 선 하나를 그린 이미지 (drawLine=false 면 빈 캔버스) */
    public static byte[] image(String format, int w, int h, boolean drawLine) throws Exception {
        int type = "png".equals(format) ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;
        BufferedImage img = new BufferedImage(w, h, type);
        Graphics2D g = img.createGraphics();
        if (type == BufferedImage.TYPE_INT_RGB) {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, w, h);
        }
        if (drawLine) {
            g.setColor(Color.BLACK);
            g.drawLine(2, 2, w - 3, h - 3);
        }
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, format, out);
        return out.toByteArray();
    }

    @Test
    void 정상_PNG와_JPEG는_정규화된_dataURL로_통과한다() throws Exception {
        byte[] png = image("png", 300, 120, true);
        SignatureImageValidator.Validated v = SignatureImageValidator.validate("  " + dataUrl("image/png", png) + "\n");
        assertThat(v.mimeType()).isEqualTo("image/png");
        assertThat(v.bytes()).isEqualTo(png);
        assertThat(v.dataUrl()).isEqualTo(dataUrl("image/png", png));

        assertThat(SignatureImageValidator.validate(dataUrl("image/jpeg", image("jpg", 300, 120, true))).mimeType())
            .isEqualTo("image/jpeg");
    }

    @Test
    void dataURL이_아니거나_허용되지_않은_형식은_거부한다() {
        for (String bad : new String[]{
            null, "", "javascript:alert(1)",
            "data:text/html;base64,PHNjcmlwdD4=",
            "data:image/svg+xml;base64,PHN2Zy8+",
            "data:image/png,rawdata",
            "data:image/png;base64,@@@",
            "https://evil.example/sig.png",
        }) {
            assertThatThrownBy(() -> SignatureImageValidator.validate(bad))
                .as(String.valueOf(bad)).isInstanceOf(ResponseStatusException.class);
        }
    }

    @Test
    void 선언한_형식과_내용이_다르면_거부한다() throws Exception {
        byte[] png = image("png", 300, 120, true);
        assertThatThrownBy(() -> SignatureImageValidator.validate(dataUrl("image/jpeg", png)))
            .isInstanceOf(ResponseStatusException.class);
        // PNG 시그니처 뒤가 깨진 파일
        byte[] broken = java.util.Arrays.copyOf(png, 40);
        assertThatThrownBy(() -> SignatureImageValidator.validate(dataUrl("image/png", broken)))
            .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void 빈_서명과_과대_이미지는_거부한다() throws Exception {
        assertThatThrownBy(() -> SignatureImageValidator.validate(dataUrl("image/png", image("png", 300, 120, false))))
            .hasMessageContaining("빈 서명");
        assertThatThrownBy(() -> SignatureImageValidator.validate(dataUrl("image/png", image("png", 2001, 100, true))))
            .isInstanceOf(ResponseStatusException.class);
        byte[] tooBig = new byte[SignatureImageValidator.MAX_BYTES + 1];
        System.arraycopy(image("png", 10, 10, true), 0, tooBig, 0, 8);
        assertThatThrownBy(() -> SignatureImageValidator.validate(dataUrl("image/png", tooBig)))
            .hasMessageContaining("512KB");
    }
}
