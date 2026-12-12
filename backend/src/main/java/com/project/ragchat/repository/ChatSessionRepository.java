package com.project.ragchat.repository;

import com.project.ragchat.model.entity.ChatSession;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ChatSessionRepository extends JpaRepository<ChatSession, UUID> {

    List<ChatSession> findByUserIdOrderByUpdatedAtDesc(UUID userId);

    Optional<ChatSession> findByIdAndUserId(UUID id, UUID userId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE ChatSession s
            SET s.title = CASE WHEN s.title = :defaultTitle THEN :candidateTitle ELSE s.title END,
                s.updatedAt = CASE WHEN s.updatedAt IS NULL OR s.updatedAt < :updatedAt THEN :updatedAt ELSE s.updatedAt END
            WHERE s.id = :sessionId AND s.userId = :userId
            """)
    int updateTitleIfDefaultAndTouchUpdatedAt(
            @Param("sessionId") UUID sessionId,
            @Param("userId") UUID userId,
            @Param("defaultTitle") String defaultTitle,
            @Param("candidateTitle") String candidateTitle,
            @Param("updatedAt") LocalDateTime updatedAt
    );

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE ChatSession s
            SET s.updatedAt = CASE WHEN s.updatedAt IS NULL OR s.updatedAt < :updatedAt THEN :updatedAt ELSE s.updatedAt END
            WHERE s.id = :sessionId
            """)
    int touchUpdatedAt(
            @Param("sessionId") UUID sessionId,
            @Param("updatedAt") LocalDateTime updatedAt
    );
}
