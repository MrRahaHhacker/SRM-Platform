package com.srm.erp.controller;

import com.srm.erp.common.ApiException;
import com.srm.erp.common.ApiResponse;
import com.srm.erp.domain.entity.SupplierDocumentEntity;
import com.srm.erp.domain.repository.SupplierDocumentRepository;
import com.srm.erp.domain.repository.SupplierRepository;
import com.srm.erp.security.AuthenticatedUser;
import com.srm.erp.security.SecurityHelper;
import com.srm.erp.service.AuditService;
import com.srm.erp.service.DocumentStorageService;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

@RestController
@RequestMapping("/api/v1/suppliers/{supplierId}/documents")
public class SupplierDocumentController {

    private static final Set<String> ALLOWED_DOC_TYPES = Set.of(
            "GST_CERTIFICATE", "PAN_CARD", "ISO_CERTIFICATE", "BANK_PROOF", "MSME_CERTIFICATE", "OTHER"
    );

    private final SupplierRepository supplierRepository;
    private final SupplierDocumentRepository docRepository;
    private final DocumentStorageService storageService;
    private final AuditService auditService;

    public SupplierDocumentController(
            SupplierRepository supplierRepository,
            SupplierDocumentRepository docRepository,
            DocumentStorageService storageService,
            AuditService auditService
    ) {
        this.supplierRepository = supplierRepository;
        this.docRepository = docRepository;
        this.storageService = storageService;
        this.auditService = auditService;
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('SUPPLIER_VERIFIER','SRM_ADMIN','SUPER_ADMIN','AUDITOR','SUPPLIER_USER','PROCUREMENT_BUYER')")
    public ApiResponse<List<Map<String, Object>>> list(@PathVariable UUID supplierId) {
        enforceTenantAccess(SecurityHelper.requireCurrentUser(), supplierId);
        List<Map<String, Object>> docs = docRepository.findBySupplierIdOrderByUploadedAtDesc(supplierId)
                .stream().map(this::sanitize).toList();
        return ApiResponse.ok("Supplier documents retrieved successfully", docs);
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('SRM_ADMIN','SUPER_ADMIN','SUPPLIER_USER')")
    @Transactional
    public ResponseEntity<ApiResponse<Map<String, Object>>> upload(
            @PathVariable UUID supplierId,
            @RequestParam("documentType") String rawType,
            @RequestParam(value = "expiryDate", required = false) String expiryRaw,
            @RequestParam("file") MultipartFile file
    ) {
        AuthenticatedUser actor = SecurityHelper.requireCurrentUser();
        enforceTenantAccess(actor, supplierId);

        if (!supplierRepository.existsById(supplierId)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Supplier not found");
        }
        String docType = rawType.trim().toUpperCase();
        if (!ALLOWED_DOC_TYPES.contains(docType)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Unsupported document type");
        }

        DocumentStorageService.StoredDocument stored = storageService.store(file);
        int nextVersion = docRepository.findMaxVersion(supplierId, docType) + 1;

        SupplierDocumentEntity entity = new SupplierDocumentEntity();
        entity.setSupplierId(supplierId);
        entity.setDocumentType(docType);
        entity.setOriginalFilename(stored.originalFilename());
        entity.setStorageKey(stored.storageKey());
        entity.setContentType(stored.contentType());
        entity.setSizeBytes(stored.sizeBytes());
        entity.setSha256Checksum(stored.sha256Checksum());
        entity.setVersionNumber(nextVersion);
        entity.setReviewStatus("PENDING");
        entity.setUploadedBy(actor.userId());
        if (expiryRaw != null && !expiryRaw.isBlank()) {
            entity.setExpiryDate(LocalDate.parse(expiryRaw.trim()));
        }

        entity = docRepository.save(entity);
        auditService.recordSimple(actor, "SUPPLIER_DOCUMENT_UPLOADED", "SUPPLIER_DOCUMENT", entity.getDocumentId(), supplierId, "SUCCESS", docType + " v" + nextVersion);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok("Supplier document uploaded for verification", sanitize(entity)));
    }

    @GetMapping("/{documentId}/content")
    @PreAuthorize("hasAnyRole('SUPPLIER_VERIFIER','SRM_ADMIN','SUPER_ADMIN','AUDITOR','SUPPLIER_USER','PROCUREMENT_BUYER')")
    public ResponseEntity<byte[]> download(@PathVariable UUID supplierId, @PathVariable UUID documentId) {
        enforceTenantAccess(SecurityHelper.requireCurrentUser(), supplierId);
        SupplierDocumentEntity doc = docRepository.findBySupplierIdAndDocumentId(supplierId, documentId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Supplier document not found"));

        byte[] bytes = storageService.load(doc.getStorageKey());
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_OCTET_STREAM);
        headers.setContentDisposition(ContentDisposition.attachment().filename(doc.getOriginalFilename(), StandardCharsets.UTF_8).build());
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("X-Document-SHA256", doc.getSha256Checksum());
        return ResponseEntity.ok().headers(headers).body(bytes);
    }

    @PostMapping("/{documentId}/review")
    @PreAuthorize("hasAnyRole('SUPPLIER_VERIFIER','SRM_ADMIN')")
    @Transactional
    public ApiResponse<Map<String, Object>> review(
            @PathVariable UUID supplierId,
            @PathVariable UUID documentId,
            @RequestBody Map<String, String> body
    ) {
        AuthenticatedUser actor = SecurityHelper.requireCurrentUser();
        String decision = body.getOrDefault("decision", "").trim().toUpperCase();
        String remarks = body.getOrDefault("remarks", "").trim();
        if (!Set.of("VERIFY", "REJECT").contains(decision)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Decision must be VERIFY or REJECT");
        }
        if ("REJECT".equals(decision) && remarks.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Remarks are required when rejecting a document");
        }

        SupplierDocumentEntity doc = docRepository.findBySupplierIdAndDocumentId(supplierId, documentId)
                .filter(d -> "PENDING".equals(d.getReviewStatus()))
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Pending supplier document not found"));

        String nextStatus = "VERIFY".equals(decision) ? "VERIFIED" : "REJECTED";
        doc.setReviewStatus(nextStatus);
        doc.setReviewedBy(actor.userId());
        doc.setReviewedAt(Instant.now());
        doc.setReviewRemarks(remarks.isBlank() ? null : remarks);
        doc = docRepository.save(doc);

        auditService.recordSimple(actor, "SUPPLIER_DOCUMENT_" + nextStatus, "SUPPLIER_DOCUMENT", documentId, supplierId, "SUCCESS", remarks.isBlank() ? null : remarks);
        return ApiResponse.ok("Supplier document review recorded", sanitize(doc));
    }

    private void enforceTenantAccess(AuthenticatedUser actor, UUID supplierId) {
        if (actor.isSupplierScopedOnly() && !Objects.equals(actor.supplierId(), supplierId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "You can only access documents for your own supplier organization");
        }
    }

    private Map<String, Object> sanitize(SupplierDocumentEntity doc) {
        boolean isExpired = doc.getExpiryDate() != null && doc.getExpiryDate().isBefore(LocalDate.now());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("documentId", doc.getDocumentId());
        m.put("supplierId", doc.getSupplierId());
        m.put("documentType", doc.getDocumentType());
        m.put("originalFilename", doc.getOriginalFilename());
        m.put("contentType", doc.getContentType());
        m.put("sizeBytes", doc.getSizeBytes());
        m.put("sha256Checksum", doc.getSha256Checksum());
        m.put("versionNumber", doc.getVersionNumber());
        m.put("reviewStatus", isExpired && !"REJECTED".equals(doc.getReviewStatus()) ? "EXPIRED" : doc.getReviewStatus());
        m.put("expiryDate", doc.getExpiryDate());
        m.put("isExpired", isExpired);
        m.put("reviewRemarks", doc.getReviewRemarks());
        m.put("uploadedAt", doc.getUploadedAt());
        m.put("reviewedAt", doc.getReviewedAt());
        return m;
    }
}
