package com.groupware.board.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;

@Entity
@Table(name = "board_posts")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class BoardPostEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long postId;

    @Column(nullable = false) private Long boardId;
    @Column(nullable = false, length = 10) private String companyCode;
    @Column(nullable = false, length = 64) private String deptId;
    @Column(nullable = false, length = 64) private String authorUserId;
    @Column(nullable = false, length = 255) private String title;
    @Column(columnDefinition = "TEXT", nullable = false) private String contentHtml;
    @Column(nullable = false, length = 20) @Builder.Default private String securityLevel = "INTERNAL";
    @Column(nullable = false) @Builder.Default private boolean isPinned = false;
    @Column(nullable = false) @Builder.Default private int viewCount = 0;
    @Column(nullable = false, updatable = false) @Builder.Default private Instant createdAtUtc = Instant.now();
}
