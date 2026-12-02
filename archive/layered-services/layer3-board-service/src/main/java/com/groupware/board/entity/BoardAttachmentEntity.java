package com.groupware.board.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;

/** [antwork BoardFile 패턴 + 법인 격리/보안등급 확장 JPA 엔티티] */
@Entity
@Table(name = "board_attachments")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class BoardAttachmentEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long fileId;

    @Column(nullable = false) private Long postId;
    @Column(nullable = false, length = 10) private String companyCode;
    @Column(nullable = false, length = 255) private String originalName;
    @Column(nullable = false, unique = true, length = 255) private String storedKey;
    @Column(nullable = false, length = 100) private String contentType;
    @Column(nullable = false) private long fileSizeBytes;
    @Column(nullable = false, length = 20) @Builder.Default private String securityLevel = "INTERNAL";
    @Column(nullable = false, length = 64) private String uploadedBy;
    @Column(nullable = false, updatable = false) @Builder.Default private Instant uploadedAtUtc = Instant.now();
}
