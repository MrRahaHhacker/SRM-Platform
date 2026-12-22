package com.srm.erp.domain.repository;

import com.srm.erp.domain.entity.SupplierReviewEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface SupplierReviewRepository extends JpaRepository<SupplierReviewEntity, UUID> {
    List<SupplierReviewEntity> findBySupplierIdOrderByDecidedAtDesc(UUID supplierId);
}
