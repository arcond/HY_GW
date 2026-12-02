package com.groupware.board.repository;

import com.groupware.board.entity.BoardAttachmentEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface BoardAttachmentRepository extends JpaRepository<BoardAttachmentEntity, Long> {
    List<BoardAttachmentEntity> findByPostIdOrderByUploadedAtUtcAsc(Long postId);
}
