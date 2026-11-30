package com.server.repository;

import com.server.model.User;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public interface UserRepository extends JpaRepository<User, Long> {

    /**
     * The account with this email, whatever its capitals (Emails). Two old accounts can
     * differ only in capitals (from before emails were normalised): then the one spelled
     * exactly as given, else the all-lowercase one, else the oldest.
     */
    @Query(value = """
            SELECT * FROM users WHERE lower(email) = lower(:email)
             ORDER BY (email = :email) DESC, (email = lower(:email)) DESC, id LIMIT 1""", nativeQuery = true)
    Optional<User> findByEmail(@Param("email") String email);

    /** Records a successful sign-in. A direct update, so no other column (not even updated_at) changes. */
    @Modifying(flushAutomatically = true)
    @Query("update User u set u.lastLoginAt = :at where u.id = :id")
    void markSignedIn(@Param("id") Long id, @Param("at") Instant at);
    /**
     * Sets only the profile photo (MediaService). A direct update, so a password reset,
     * deactivation or sign-out saved while the photo was uploading is never overwritten.
     */
    @Modifying(flushAutomatically = true)
    @Query("update User u set u.avatarUrl = :url, u.updatedAt = :at where u.id = :id")
    int updateAvatarUrl(@Param("id") Long id, @Param("url") String url, @Param("at") Instant at);

    /** Which of these lowercase emails an account has, whatever its capitals (in lowercase). */
    @Query("select lower(u.email) from User u where lower(u.email) in :emails")
    List<String> findTakenEmails(@Param("emails") java.util.Collection<String> emails);

    /** Whether an account has this email, whatever its capitals. */
    @Query("select count(u) > 0 from User u where lower(u.email) = lower(:email)")
    boolean existsByEmail(@Param("email") String email);

    /** A staff member only if they work for this owner. */
    Optional<User> findByIdAndOwnerId(Long id, Long ownerId);

    List<User> findByOwnerIdOrderById(Long ownerId);

    /** Just the name, for the activity log. */
    @Query("select u.name from User u where u.id = :id")
    Optional<String> findNameById(@Param("id") Long id);

    /** Row lock on an owner — serialises their firm requests so per-owner limits hold. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.id = :id")
    Optional<User> findByIdForUpdate(@Param("id") Long id);
}
