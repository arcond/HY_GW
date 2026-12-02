package com.groupware.runtime.approval;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.Arrays;
import java.util.Base64;
import java.util.Iterator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * [전자서명 이미지 검증]
 * 저장된 서명은 결재 화면에서 <img src> 로 그대로 쓰이므로 서버가 형식을 엄격히 강제한다.
 * - 입력은 data:image/png|jpeg;base64,... 만 허용 (javascript:, data:text/html, SVG 등 차단).
 * - Base64를 엄격 모드로 디코드하고, 디코드 크기 512KB 이하.
 * - 파일 시그니처가 선언한 MIME과 같아야 한다.
 * - 이미지 헤더의 크기를 먼저 읽어 상한(2000x1000)을 넘으면 픽셀을 풀기 전에 거부한다 (압축 폭탄 차단).
 * - 실제로 디코드되는 이미지여야 하고, 완전히 빈(투명/흰색) 서명은 거부한다.
 * - 저장 값은 디코드한 바이트로 다시 만든 정규화된 data URL이다 (입력 문자열을 그대로 저장하지 않음).
 */
public final class SignatureImageValidator {

    static final int MAX_BYTES = 512 * 1024;
    static final int MAX_WIDTH = 2000;
    static final int MAX_HEIGHT = 1000;
    /** Base64 문자열 상한 (512KB 디코드 크기 + 여유). 디코드 전에 거대 입력을 거른다. */
    private static final int MAX_INPUT_CHARS = 700_000 + 64;

    private static final Pattern DATA_URL = Pattern.compile("^data:(image/(?:png|jpeg));base64,([A-Za-z0-9+/]+={0,2})$");
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};

    private SignatureImageValidator() {}

    /** 검증 결과: MIME, 원본 바이트, 정규화된 data URL */
    public record Validated(String mimeType, byte[] bytes, String dataUrl) {}

    public static Validated validate(String input) {
        if (input == null || input.isBlank()) {
            throw bad("서명 이미지가 필요합니다.");
        }
        if (input.length() > MAX_INPUT_CHARS) {
            throw bad("서명 이미지는 512KB 이하만 허용됩니다.");
        }
        Matcher m = DATA_URL.matcher(input.strip());
        if (!m.matches()) {
            throw bad("서명은 PNG 또는 JPEG 이미지(data URL)만 허용됩니다.");
        }
        String mime = m.group(1);
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(m.group(2));
        } catch (IllegalArgumentException e) {
            throw bad("서명 이미지 인코딩이 올바르지 않습니다.");
        }
        if (bytes.length == 0 || bytes.length > MAX_BYTES) {
            throw bad("서명 이미지는 512KB 이하만 허용됩니다.");
        }
        byte[] magic = "image/png".equals(mime) ? PNG : JPEG;
        if (bytes.length < magic.length || !Arrays.equals(bytes, 0, magic.length, magic, 0, magic.length)) {
            throw bad("서명 이미지 내용이 형식(" + mime + ")과 일치하지 않습니다.");
        }

        checkDimensions(bytes);
        BufferedImage image;
        try {
            image = ImageIO.read(new ByteArrayInputStream(bytes));
        } catch (Exception e) {
            image = null;
        }
        if (image == null) {
            throw bad("서명 이미지를 읽을 수 없습니다.");
        }
        if (isBlank(image)) {
            throw bad("빈 서명은 저장할 수 없습니다.");
        }
        return new Validated(mime, bytes, "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(bytes));
    }

    /** 픽셀을 풀기 전에 헤더의 가로·세로만 읽어 상한을 확인한다. */
    private static void checkDimensions(byte[] bytes) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) throw bad("서명 이미지를 읽을 수 없습니다.");
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                int w = reader.getWidth(0);
                int h = reader.getHeight(0);
                if (w <= 0 || h <= 0 || w > MAX_WIDTH || h > MAX_HEIGHT) {
                    throw bad("서명 이미지는 " + MAX_WIDTH + "x" + MAX_HEIGHT + " 이하만 허용됩니다.");
                }
            } finally {
                reader.dispose();
            }
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw bad("서명 이미지를 읽을 수 없습니다.");
        }
    }

    /** 모든 픽셀이 투명이거나 거의 흰색이면 빈 서명으로 본다. */
    private static boolean isBlank(BufferedImage img) {
        boolean alpha = img.getColorModel().hasAlpha();
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                int argb = img.getRGB(x, y);
                int a = alpha ? (argb >>> 24) : 0xFF;
                int r = (argb >> 16) & 0xFF, g = (argb >> 8) & 0xFF, b = argb & 0xFF;
                if (a > 16 && (r < 235 || g < 235 || b < 235)) return false;
            }
        }
        return true;
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
