package com.server.repository;

import com.server.model.StaffRole;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface StaffRoleRepository extends JpaRepository<StaffRole, Long> {

    /** The own roles of these owners' accounts, by name. */
    @Query("select r from StaffRole r where r.owner.id in :ownerIds order by lower(r.name), r.id")
    List<StaffRole> findByOwnerIds(@Param("ownerIds") Collection<Long> ownerIds);

    /** One role, locked: a change and a delete of the same role take turns. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from StaffRole r where r.id = :id")
    Optional<StaffRole> findByIdForUpdate(@Param("id") Long id);

    /** Whether the owner already has a role of this name (any case), other than {@code exceptId}. */
    @Query("select count(r) > 0 from StaffRole r where r.owner.id = :ownerId and lower(r.name) = lower(:name)"
            + " and (:exceptId is null or r.id <> :exceptId)")
    boolean nameTaken(@Param("ownerId") Long ownerId, @Param("name") String name, @Param("exceptId") Long exceptId);
}
