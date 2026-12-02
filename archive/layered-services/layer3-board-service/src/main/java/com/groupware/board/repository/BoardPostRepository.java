package com.groupware.board.repository;

import com.groupware.board.entity.BoardPostEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface BoardPostRepository extends JpaRepository<BoardPostEntity, Long> {
    List<BoardPostEntity> findByBoardIdAndCompanyCodeInOrderByIsPinnedDescCreatedAtUtcDesc(Long boardId, List<String> codes);
}
