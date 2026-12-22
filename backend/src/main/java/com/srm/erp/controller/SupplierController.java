package com.srm.erp.controller;

import com.srm.erp.common.ApiResponse;
import com.srm.erp.security.AuthenticatedUser;
import com.srm.erp.security.SecurityHelper;
import com.srm.erp.service.SupplierService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/suppliers")
public class SupplierController {

    private final SupplierService supplierService;

    public SupplierController(SupplierService supplierService) {
        this.supplierService = supplierService;
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('PROCUREMENT_BUYER','SUPPLIER_VERIFIER','SRM_ADMIN','SUPER_ADMIN','AUDITOR','SUPPLIER_USER')")
    public ApiResponse<List<Map<String, Object>>> list() {
        return ApiResponse.ok("Suppliers retrieved successfully", supplierService.listSuppliers(SecurityHelper.requireCurrentUser()));
    }

    @PostMapping
    public ResponseEntity<ApiResponse<Map<String, Object>>> register(@RequestBody Map<String, Object> body) {
        AuthenticatedUser actorOrNull = SecurityHelper.currentUserOptional().orElse(null);
        Map<String, Object> created = supplierService.registerSupplier(actorOrNull, body);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok("Supplier registered successfully", created));
    }

    @GetMapping("/{supplierId}")
    @PreAuthorize("hasAnyRole('PROCUREMENT_BUYER','SUPPLIER_VERIFIER','SRM_ADMIN','SUPER_ADMIN','AUDITOR','SUPPLIER_USER')")
    public ApiResponse<Map<String, Object>> detail(@PathVariable UUID supplierId) {
        return ApiResponse.ok("Supplier retrieved successfully",
                supplierService.getSupplierDetailed(SecurityHelper.requireCurrentUser(), supplierId));
    }

    @PostMapping("/{supplierId}/submit")
    @PreAuthorize("hasAnyRole('SRM_ADMIN','SUPPLIER_USER')")
    public ApiResponse<Map<String, Object>> submit(@PathVariable UUID supplierId) {
        return ApiResponse.ok("Supplier submitted for verification",
                supplierService.submitForReview(SecurityHelper.requireCurrentUser(), supplierId));
    }

    @PostMapping("/{supplierId}/start-review")
    @PreAuthorize("hasAnyRole('SUPPLIER_VERIFIER','SRM_ADMIN')")
    public ApiResponse<Map<String, Object>> startReview(@PathVariable UUID supplierId) {
        return ApiResponse.ok("Supplier review started",
                supplierService.startReview(SecurityHelper.requireCurrentUser(), supplierId));
    }

    @PostMapping("/{supplierId}/decision")
    @PreAuthorize("hasAnyRole('SUPPLIER_VERIFIER','SRM_ADMIN')")
    public ApiResponse<Map<String, Object>> decision(@PathVariable UUID supplierId, @RequestBody Map<String, String> body) {
        return ApiResponse.ok("Supplier review decision recorded",
                supplierService.decide(SecurityHelper.requireCurrentUser(), supplierId, body.get("decision"), body.get("remarks")));
    }

    @PostMapping("/{supplierId}/sap-mapping")
    @PreAuthorize("hasAnyRole('SRM_ADMIN','PROCUREMENT_BUYER')")
    public ApiResponse<Map<String, Object>> mapSap(@PathVariable UUID supplierId, @RequestBody Map<String, String> body) {
        return ApiResponse.ok("SAP Vendor Code mapped and supplier activated",
                supplierService.mapSapVendorCode(SecurityHelper.requireCurrentUser(), supplierId, body.get("sapSystemCode"), body.get("sapVendorCode")));
    }

    @PostMapping("/{supplierId}/status")
    @PreAuthorize("hasAnyRole('SRM_ADMIN','SUPER_ADMIN')")
    public ApiResponse<Map<String, Object>> changeStatus(@PathVariable UUID supplierId, @RequestBody Map<String, String> body) {
        return ApiResponse.ok("Supplier status updated",
                supplierService.changeStatus(SecurityHelper.requireCurrentUser(), supplierId, body.get("status"), body.get("reason")));
    }
}
