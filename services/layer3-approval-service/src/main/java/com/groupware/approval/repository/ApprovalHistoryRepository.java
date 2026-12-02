package com.groupware.approval.repository;

import com.groupware.approval.entity.ApprovalHistoryEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface ApprovalHistoryRepository extends JpaRepository<ApprovalHistoryEntity, Long> {
    List<ApprovalHistoryEntity> findByDocIdOrderByOccurredAtUtcAsc(Long docId);
}
