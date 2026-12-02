package com.groupware.approval.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;

/**
 * [JoinWorkGW AgencyVO 패턴 통합 JPA 엔티티]
 * 결재자 부재 시 대결(위임) 권한을 법인 격리(companyCode) 및 유효 기간(UTC) 단위로 통제합니다.
 */
@Entity
@Table(name = "approval_agencies")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ApprovalAgencyEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long agencyId;

    @Column(nullable = false, length = 10) private String companyCode;
    @Column(nullable = false, length = 64) private String granterUserId;
    @Column(nullable = false, length = 64) private String agencyUserId;
    @Column(nullable = false, length = 30) @Builder.Default private String agencyScope = "INTERNAL";
    @Column(nullable = false) private Instant validFromUtc;
    @Column(nullable = false) private Instant validToUtc;
    @Column(nullable = false) @Builder.Default private boolean activeYn = true;
}
