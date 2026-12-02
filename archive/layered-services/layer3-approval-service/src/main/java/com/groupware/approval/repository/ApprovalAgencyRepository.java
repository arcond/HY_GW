package com.groupware.approval.repository;

import com.groupware.approval.entity.ApprovalAgencyEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.time.Instant;
import java.util.Optional;

public interface ApprovalAgencyRepository extends JpaRepository<ApprovalAgencyEntity, Long> {
    Optional<ApprovalAgencyEntity> findFirstByCompanyCodeAndGranterUserIdAndAgencyUserIdAndActiveYnTrueAndValidFromUtcBeforeAndValidToUtcAfter(
        String companyCode, String granterUserId, String agencyUserId, Instant now1, Instant now2
    );
}
