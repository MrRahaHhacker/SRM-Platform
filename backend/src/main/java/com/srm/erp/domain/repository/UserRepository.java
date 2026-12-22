package com.srm.erp.domain.repository;

import com.srm.erp.domain.entity.UserEntity;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends JpaRepository<UserEntity, UUID> {

    @EntityGraph(attributePaths = {"roles", "supplier"})
    Optional<UserEntity> findByEmailIgnoreCase(String email);

    @EntityGraph(attributePaths = {"roles", "supplier"})
    @Query("SELECT u FROM UserEntity u WHERE u.userId = :id")
    Optional<UserEntity> findWithRolesById(@Param("id") UUID id);

    @EntityGraph(attributePaths = {"roles", "supplier"})
    @Query("SELECT u FROM UserEntity u ORDER BY u.createdAt DESC")
    List<UserEntity> findAllWithRoles();

    @EntityGraph(attributePaths = {"roles", "supplier"})
    @Query("SELECT u FROM UserEntity u WHERE u.supplier.supplierId = :supplierId ORDER BY u.createdAt DESC")
    List<UserEntity> findAllBySupplierId(@Param("supplierId") UUID supplierId);

    boolean existsByEmailIgnoreCase(String email);

    @Query("SELECT COUNT(u) > 0 FROM UserEntity u JOIN u.roles r WHERE r.roleCode = 'SUPER_ADMIN'")
    boolean existsAnySuperAdmin();
}
