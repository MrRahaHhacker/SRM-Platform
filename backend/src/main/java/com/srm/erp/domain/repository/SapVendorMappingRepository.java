package com.srm.erp.domain.repository;

import com.srm.erp.domain.entity.SapVendorMappingEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SapVendorMappingRepository extends JpaRepository<SapVendorMappingEntity, UUID> {
    List<SapVendorMappingEntity> findBySupplierIdOrderByMappedAtDesc(UUID supplierId);

    Optional<SapVendorMappingEntity> findBySapSystemCodeAndSapVendorCodeAndActiveTrue(String sapSystemCode, String sapVendorCode);

    @Modifying
    @Query("UPDATE SapVendorMappingEntity m SET m.active = false WHERE m.supplierId = :supId AND m.active = true")
    int deactivateAllForSupplier(@Param("supId") UUID supplierId);
}
