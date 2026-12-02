package com.groupware.approval.repository;

import com.groupware.approval.entity.UserSignatureEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

public interface UserSignatureRepository extends JpaRepository<UserSignatureEntity, Long> {
    Optional<UserSignatureEntity> findByUserIdAndCompanyCodeAndActiveYnTrue(String userId, String companyCode);
}
