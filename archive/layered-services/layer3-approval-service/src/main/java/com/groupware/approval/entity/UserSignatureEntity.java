package com.groupware.approval.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;

/**
 * [SunghoPaint_Groupware SignatureController 패턴 통합 JPA 엔티티]
 * - 임직원이 결재 시 사용할 전자서명(PNG/Base64)을 법인 격리(companyCode) 및 SHA-256 무결성 해시와 함께 보관합니다.
 */
@Entity
@Table(name = "user_signatures")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class UserSignatureEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long signatureId;

    @Column(nullable = false, length = 64) private String userId;
    @Column(nullable = false, length = 10) private String companyCode;
    @Column(nullable = false, length = 30) @Builder.Default private String mimeType = "image/png";
    @Column(columnDefinition = "TEXT", nullable = false) private String imageBase64;
    @Column(nullable = false, length = 64) private String sha256Checksum;
    @Column(nullable = false) @Builder.Default private boolean activeYn = true;
    @Column(nullable = false) @Builder.Default private Instant updatedAtUtc = Instant.now();
}
