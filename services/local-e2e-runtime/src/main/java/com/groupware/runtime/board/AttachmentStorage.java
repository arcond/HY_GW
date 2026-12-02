package com.groupware.runtime.board;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;

/**
 * [첨부파일 로컬 저장소] 운영에서는 같은 인터페이스로 객체 스토리지(S3/MinIO)로 바꾼다.
 * - 저장 키 = 법인코드/UUID.확장자. 사용자 입력(파일명)은 경로에 쓰지 않는다 (경로 조작 차단).
 * - 키를 경로로 풀 때 저장소 루트 밖으로 나가면 거부한다 (DB 값이 오염돼도 다른 파일을 읽지 못하게 이중 방어).
 */
@Component
public class AttachmentStorage {

    private static final Logger log = LoggerFactory.getLogger(AttachmentStorage.class);

    private final Path root;

    public AttachmentStorage(@Value("${groupware.storage.board-files-root:./storage/board-files}") String root) {
        this.root = Path.of(root).toAbsolutePath().normalize();
    }

    /** 새 저장 키를 만들고 내용을 기록한다. 같은 키가 있으면 덮어쓰지 않고 실패한다. */
    public String store(String companyCode, String extension, byte[] content) throws IOException {
        String key = companyCode + "/" + UUID.randomUUID() + "." + extension;
        Path target = resolve(key);
        Files.createDirectories(target.getParent());
        Files.write(target, content, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        return key;
    }

    public Path resolve(String key) {
        Path p = root.resolve(key).normalize();
        if (!p.startsWith(root)) {
            throw new IllegalArgumentException("저장소 밖 경로는 허용되지 않습니다.");
        }
        return p;
    }

    /** 업무 트랜잭션이 롤백되면 이미 쓴 파일을 지운다 (DB에 없는 고아 파일 방지). */
    public void deleteQuietly(String key) {
        try {
            Files.deleteIfExists(resolve(key));
        } catch (Exception e) {
            log.warn("첨부파일 정리 실패: key={}, reason={}", key, e.getMessage());
        }
    }
}
