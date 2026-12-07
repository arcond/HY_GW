package com.groupware.runtime.common;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.server.ResponseStatusException;

/**
 * [업로드 용량 초과 응답] 멀티파트 상한(spring.servlet.multipart) 초과를 500이 아닌 413으로 돌려준다.
 * [거부 사유] 서비스가 던진 ResponseStatusException 의 사유(사용자용 한국어 문장)를 응답 detail 에 담는다.
 *   기본 오류 응답은 사유를 빼서 화면에 "Bad Request" 만 보였다. 다른 예외(500 등)는 그대로 두어 내부 정보를 내보내지 않는다.
 */
@RestControllerAdvice
public class UploadLimitAdvice {

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ProblemDetail tooLarge(MaxUploadSizeExceededException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.PAYLOAD_TOO_LARGE, "첨부파일은 20MB 이하만 업로드할 수 있습니다.");
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ProblemDetail rejected(ResponseStatusException e) {
        return ProblemDetail.forStatusAndDetail(e.getStatusCode(), e.getReason() == null ? "요청이 거부되었습니다." : e.getReason());
    }
}
