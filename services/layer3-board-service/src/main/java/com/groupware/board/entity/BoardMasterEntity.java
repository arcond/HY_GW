package com.groupware.board.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;

/** [antwork BoardCategory 패턴 + 관리자 동적 게시판 생성 JPA 엔티티] */
@Entity
@Table(name = "board_masters")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class BoardMasterEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long boardId;

    @Column(nullable = false, length = 10) private String companyCode;
    @Column(nullable = false, length = 50) private String boardCode;
    @Column(nullable = false, length = 120) private String boardName;
    @Column(columnDefinition = "TEXT") private String description;
    @Column(nullable = false) @Builder.Default private boolean allowSecretComment = false;
    @Column(nullable = false) @Builder.Default private boolean allowAttachment = true;
    @Column(nullable = false) @Builder.Default private boolean trackReadReceipt = false; // todakTodak NoCheckVO 패턴
    @Column(nullable = false) @Builder.Default private boolean activeYn = true;
    @Column(nullable = false, length = 64) private String createdBy;
    @Column(nullable = false, updatable = false) @Builder.Default private Instant createdAtUtc = Instant.now();
}
