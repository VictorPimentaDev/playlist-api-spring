package io.github.victorpimentadev.playlists.auth;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

interface UserRepository extends JpaRepository<User, UUID> {

    Optional<User> findByEmail(String email);

    /**
     * Empty when the email is taken. A duplicate is not an error here, so neither the database nor the
     * application logs it, and a log never gains the email. ON CONFLICT also settles concurrent registrations.
     */
    @Transactional
    @Query(value = """
            insert into users (id, email, password_hash, created_at)
            values (gen_random_uuid(), :email, :passwordHash, :createdAt)
            on conflict (email) do nothing
            returning *
            """, nativeQuery = true)
    Optional<User> insertIfAbsent(@Param("email") String email, @Param("passwordHash") String passwordHash,
            @Param("createdAt") Instant createdAt);
}
