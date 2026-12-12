package com.project.ragchat.repository;

import com.project.ragchat.model.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

/**
 * Spring Data JPA repository for User entities.
 * Spring generates the implementation at runtime — no boilerplate needed.
 */
@Repository
public interface UserRepository extends JpaRepository<User, UUID> {

    /**
     * Used at login to look up a user by email.
     * Spring Data derives the SQL from the method name: SELECT * FROM users WHERE email = ?
     */
    Optional<User> findByEmail(String email);

    /**
     * Used at registration to check for duplicate emails before saving.
     * More efficient than findByEmail().isPresent() since it runs EXISTS query.
     */
    boolean existsByEmail(String email);
}
