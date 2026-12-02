package com.groupware.board.repository;

import com.groupware.board.entity.BoardMasterEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface BoardMasterRepository extends JpaRepository<BoardMasterEntity, Long> {
    List<BoardMasterEntity> findByActiveYnTrueAndCompanyCodeIn(List<String> companyCodes);
}
