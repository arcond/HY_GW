package com.groupware.approval.repository;

import com.groupware.approval.entity.*;
import org.springframework.data.jpa.repository.JpaRepository;
import java.time.Instant;
import java.util.List;

public interface ApprovalFormTemplateRepository extends JpaRepository<ApprovalFormTemplateEntity, Long> {
    List<ApprovalFormTemplateEntity> findByActiveYnTrueAndCompanyCodeIn(List<String> companyCodes);
}
