package com.groupware.approval.repository;

import com.groupware.approval.entity.ApprovalDocumentEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface ApprovalDocumentRepository extends JpaRepository<ApprovalDocumentEntity, Long> {
    List<ApprovalDocumentEntity> findByCompanyCodeOrderByCreatedAtUtcDesc(String companyCode);
}
