package com.srm.erp.domain.repository;

import com.srm.erp.domain.entity.SupplierEntity;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SupplierRepository extends JpaRepository<SupplierEntity, UUID> {

    @EntityGraph(attributePaths = {"address"})
    @Query("SELECT s FROM SupplierEntity s ORDER BY s.createdAt DESC")
    List<SupplierEntity> findAllWithAddress();

    @EntityGraph(attributePaths = {"address", "additionalContacts"})
    @Query("SELECT s FROM SupplierEntity s WHERE s.supplierId = :id")
    Optional<SupplierEntity> findDetailedById(@Param("id") UUID id);

    @Query(value = "SELECT nextval('seq_supplier_number')", nativeQuery = true)
    long nextSupplierNumberSeq();

    boolean existsByGstinIgnoreCase(String gstin);
}
