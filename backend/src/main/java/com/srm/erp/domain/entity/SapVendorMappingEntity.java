package com.srm.erp.domain.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "sap_vendor_mappings")
public class SapVendorMappingEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "mapping_id")
    private UUID mappingId;

    @Column(name = "supplier_id", nullable = false)
    private UUID supplierId;

    @Column(name = "sap_system_code", nullable = false, length = 40)
    private String sapSystemCode;

    @Column(name = "sap_vendor_code", nullable = false, length = 40)
    private String sapVendorCode;

    @Column(name = "is_active", nullable = false)
    private boolean active = true;

    @Column(name = "mapped_by", nullable = false)
    private UUID mappedBy;

    @Column(name = "mapped_by_name", nullable = false, length = 160)
    private String mappedByName;

    @Column(name = "mapped_at", nullable = false, updatable = false)
    private Instant mappedAt = Instant.now();

    public UUID getMappingId() { return mappingId; }
    public UUID getSupplierId() { return supplierId; }
    public void setSupplierId(UUID supplierId) { this.supplierId = supplierId; }
    public String getSapSystemCode() { return sapSystemCode; }
    public void setSapSystemCode(String sapSystemCode) { this.sapSystemCode = sapSystemCode; }
    public String getSapVendorCode() { return sapVendorCode; }
    public void setSapVendorCode(String sapVendorCode) { this.sapVendorCode = sapVendorCode; }
    public boolean isActive() { return active; }
    public void setActive(boolean active) { this.active = active; }
    public UUID getMappedBy() { return mappedBy; }
    public void setMappedBy(UUID mappedBy) { this.mappedBy = mappedBy; }
    public String getMappedByName() { return mappedByName; }
    public void setMappedByName(String mappedByName) { this.mappedByName = mappedByName; }
    public Instant getMappedAt() { return mappedAt; }
}
