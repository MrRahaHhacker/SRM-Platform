package com.srm.erp.domain.repository;

import com.srm.erp.domain.entity.SupplierStatusHistoryEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface SupplierStatusHistoryRepository extends JpaRepository<SupplierStatusHistoryEntity, UUID> {
    List<SupplierStatusHistoryEntity> findBySupplierIdOrderByChangedAtDesc(UUID supplierId);
}
