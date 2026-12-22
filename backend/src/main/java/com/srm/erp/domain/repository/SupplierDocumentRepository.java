package com.srm.erp.domain.repository;

import com.srm.erp.domain.entity.SupplierDocumentEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SupplierDocumentRepository extends JpaRepository<SupplierDocumentEntity, UUID> {
    List<SupplierDocumentEntity> findBySupplierIdOrderByUploadedAtDesc(UUID supplierId);

    Optional<SupplierDocumentEntity> findBySupplierIdAndDocumentId(UUID supplierId, UUID documentId);

    @Query("SELECT COALESCE(MAX(d.versionNumber), 0) FROM SupplierDocumentEntity d WHERE d.supplierId = :supId AND d.documentType = :docType")
    int findMaxVersion(@Param("supId") UUID supplierId, @Param("docType") String documentType);
}
