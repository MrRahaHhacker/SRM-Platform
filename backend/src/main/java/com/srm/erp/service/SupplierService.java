package com.srm.erp.service;

import com.srm.erp.common.ApiException;
import com.srm.erp.domain.entity.*;
import com.srm.erp.domain.repository.*;
import com.srm.erp.security.AuthenticatedUser;
import com.srm.erp.security.RoleCode;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

@Service
public class SupplierService {

    private static final Pattern GSTIN_REGEX = Pattern.compile("^[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]$");
    private static final Pattern PAN_REGEX = Pattern.compile("^[A-Z]{5}[0-9]{4}[A-Z]$");

    private final SupplierRepository supplierRepository;
    private final SapVendorMappingRepository sapMappingRepository;
    private final SupplierStatusHistoryRepository historyRepository;
    private final SupplierReviewRepository reviewRepository;
    private final AuditService auditService;
    private final NotificationService notificationService;

    public SupplierService(
            SupplierRepository supplierRepository,
            SapVendorMappingRepository sapMappingRepository,
            SupplierStatusHistoryRepository historyRepository,
            SupplierReviewRepository reviewRepository,
            AuditService auditService,
            NotificationService notificationService
    ) {
        this.supplierRepository = supplierRepository;
        this.sapMappingRepository = sapMappingRepository;
        this.historyRepository = historyRepository;
        this.reviewRepository = reviewRepository;
        this.auditService = auditService;
        this.notificationService = notificationService;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listSuppliers(AuthenticatedUser actor) {
        List<SupplierEntity> all = supplierRepository.findAllWithAddress();
        if (actor.isSupplierScopedOnly()) {
            all = all.stream().filter(s -> Objects.equals(s.getSupplierId(), actor.supplierId())).toList();
        }
        return all.stream().map(this::toSummaryMap).toList();
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getSupplierDetailed(AuthenticatedUser actor, UUID supplierId) {
        if (actor.isSupplierScopedOnly() && !Objects.equals(actor.supplierId(), supplierId)) {
            auditService.recordSimple(actor, "SUPPLIER_ACCESS_DENIED", "SUPPLIER", supplierId, supplierId, "DENIED", "Cross-supplier profile access attempted");
            throw new ApiException(HttpStatus.FORBIDDEN, "You can only access your own supplier organization profile");
        }
        SupplierEntity sup = supplierRepository.findDetailedById(supplierId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Supplier not found"));

        Map<String, Object> map = new LinkedHashMap<>(toSummaryMap(sup));
        map.put("statusHistory", historyRepository.findBySupplierIdOrderByChangedAtDesc(supplierId));
        map.put("reviews", reviewRepository.findBySupplierIdOrderByDecidedAtDesc(supplierId));
        map.put("sapMappings", sapMappingRepository.findBySupplierIdOrderByMappedAtDesc(supplierId));
        return map;
    }

    @Transactional
    public Map<String, Object> registerSupplier(AuthenticatedUser actorOrNull, Map<String, Object> body) {
        if (actorOrNull != null && !actorOrNull.hasAnyRole(RoleCode.PROCUREMENT_BUYER, RoleCode.SRM_ADMIN, RoleCode.SUPER_ADMIN)) {
            auditService.recordSimple(actorOrNull, "SUPPLIER_REGISTER_DENIED", "SUPPLIER", null, null, "DENIED", "Role not permitted to register suppliers");
            throw new ApiException(HttpStatus.FORBIDDEN, "Your role is not authorized to register a supplier organization");
        }

        String legalName = str(body.get("legalName"));
        String contactName = str(body.get("contactName"));
        String email = str(body.get("email"));
        String gstin = upperOrNull(body.get("gstin"));
        String pan = upperOrNull(body.get("pan"));

        if (legalName == null || legalName.length() > 200) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Legal company name is required (max 200 characters)");
        }
        if (contactName == null || contactName.length() > 160) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Primary contact name is required");
        }
        if (email == null || !email.contains("@")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "A valid contact email address is required");
        }
        if (gstin != null && !GSTIN_REGEX.matcher(gstin).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Enter a valid 15-character GSTIN");
        }
        if (pan != null && !PAN_REGEX.matcher(pan).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Enter a valid 10-character PAN");
        }
        if (gstin != null && supplierRepository.existsByGstinIgnoreCase(gstin)) {
            throw new ApiException(HttpStatus.CONFLICT, "A supplier with this GSTIN is already registered");
        }

        SupplierEntity sup = new SupplierEntity();
        sup.setSupplierNumber("SUP-" + supplierRepository.nextSupplierNumberSeq());
        sup.setLegalName(legalName);
        sup.setTradeName(str(body.get("tradeName")));
        sup.setSupplierCategory(str(body.get("supplierCategory")));
        sup.setMsmeNumber(upperOrNull(body.get("msmeNumber")));
        sup.setGstin(gstin);
        sup.setPan(pan);
        sup.setLifecycleStatus("DRAFT");
        sup.setContactName(contactName);
        sup.setEmail(email);
        sup.setPhone(str(body.get("phone")));

        String line1 = str(body.get("addressLine1"));
        String city = str(body.get("city"));
        String country = upperOrNull(body.get("countryCode"));
        if (line1 != null && city != null && country != null && country.length() == 2) {
            SupplierAddressEntity addr = new SupplierAddressEntity();
            addr.setSupplier(sup);
            addr.setAddressLine1(line1);
            addr.setCity(city);
            addr.setStateRegion(str(body.get("stateRegion")));
            addr.setPostalCode(str(body.get("postalCode")));
            addr.setCountryCode(country);
            sup.setAddress(addr);
        }

        sup = supplierRepository.save(sup);
        recordHistory(sup.getSupplierId(), null, "DRAFT", actorOrNull, contactName, "Supplier organization registered");
        auditService.record(actorOrNull, actorOrNull == null ? "SUPPLIER_SELF_REGISTRATION" : null,
                "SUPPLIER_REGISTERED", "SUPPLIER", sup.getSupplierId(), sup.getSupplierId(),
                null, null, null, "SUCCESS", null,
                Map.of("supplierNumber", sup.getSupplierNumber(), "lifecycleStatus", "DRAFT"));

        return toSummaryMap(sup);
    }

    @Transactional
    public Map<String, Object> submitForReview(AuthenticatedUser actor, UUID supplierId) {
        if (actor.isSupplierScopedOnly() && !Objects.equals(actor.supplierId(), supplierId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "You can only submit your own supplier organization");
        }
        SupplierEntity sup = requireSupplier(supplierId);
        if (!Set.of("DRAFT", "CORRECTION_REQUIRED").contains(sup.getLifecycleStatus())) {
            throw new ApiException(HttpStatus.CONFLICT, "Only draft or correction-required suppliers can be submitted");
        }
        String old = sup.getLifecycleStatus();
        sup.setLifecycleStatus("SUBMITTED");
        sup.setUpdatedAt(Instant.now());
        supplierRepository.save(sup);
        recordHistory(supplierId, old, "SUBMITTED", actor, actor.fullName(), "Submitted for qualification review");
        auditService.recordSimple(actor, "SUPPLIER_SUBMITTED", "SUPPLIER", supplierId, supplierId, "SUCCESS", null);
        return Map.of("supplierId", supplierId, "previousStatus", old, "currentStatus", "SUBMITTED");
    }

    @Transactional
    public Map<String, Object> startReview(AuthenticatedUser actor, UUID supplierId) {
        SupplierEntity sup = requireSupplier(supplierId);
        if (!Set.of("SUBMITTED", "ON_HOLD").contains(sup.getLifecycleStatus())) {
            throw new ApiException(HttpStatus.CONFLICT, "Only submitted or on-hold suppliers can enter review");
        }
        String old = sup.getLifecycleStatus();
        sup.setLifecycleStatus("UNDER_REVIEW");
        sup.setUpdatedAt(Instant.now());
        supplierRepository.save(sup);
        recordHistory(supplierId, old, "UNDER_REVIEW", actor, actor.fullName(), "Qualification review started");
        auditService.recordSimple(actor, "REVIEW_STARTED", "SUPPLIER", supplierId, supplierId, "SUCCESS", null);
        return Map.of("supplierId", supplierId, "previousStatus", old, "currentStatus", "UNDER_REVIEW");
    }

    @Transactional
    public Map<String, Object> decide(AuthenticatedUser actor, UUID supplierId, String rawDecision, String remarks) {
        // Segregation of duties: user cannot verify their own linked supplier org
        if (actor.supplierId() != null && actor.supplierId().equals(supplierId)) {
            auditService.recordSimple(actor, "SUPPLIER_DECISION_SOD_DENIED", "SUPPLIER", supplierId, supplierId, "DENIED", "Self-verification blocked");
            throw new ApiException(HttpStatus.FORBIDDEN, "Segregation of duties: you cannot approve or reject your own supplier organization");
        }

        SupplierEntity sup = requireSupplier(supplierId);
        if (!"UNDER_REVIEW".equals(sup.getLifecycleStatus())) {
            throw new ApiException(HttpStatus.CONFLICT, "Supplier must be under review before a decision");
        }

        String decision = rawDecision == null ? "" : rawDecision.trim().toUpperCase();
        String nextStatus = switch (decision) {
            case "APPROVE" -> "APPROVED";
            case "RETURN" -> "CORRECTION_REQUIRED";
            case "HOLD" -> "ON_HOLD";
            case "REJECT" -> "REJECTED";
            default -> throw new ApiException(HttpStatus.BAD_REQUEST, "Decision must be APPROVE, RETURN, HOLD, or REJECT");
        };
        if (!"APPROVE".equals(decision) && (remarks == null || remarks.isBlank())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Remarks are required for return, hold, or rejection");
        }

        String old = sup.getLifecycleStatus();
        sup.setLifecycleStatus(nextStatus);
        sup.setUpdatedAt(Instant.now());
        supplierRepository.save(sup);

        SupplierReviewEntity review = new SupplierReviewEntity();
        review.setSupplierId(supplierId);
        review.setReviewerUserId(actor.userId());
        review.setReviewerName(actor.fullName());
        review.setReviewStage("QUALIFICATION");
        review.setDecision(decision);
        review.setRemarks(remarks != null && !remarks.isBlank() ? remarks.trim() : null);
        reviewRepository.save(review);

        recordHistory(supplierId, old, nextStatus, actor, actor.fullName(), review.getRemarks());
        auditService.recordSimple(actor, "SUPPLIER_" + nextStatus, "SUPPLIER", supplierId, supplierId, "SUCCESS", review.getRemarks());
        notificationService.notifySupplierUsers(supplierId, "SUPPLIER_" + nextStatus,
                "Supplier Qualification Update: " + nextStatus,
                "Your supplier profile (" + sup.getSupplierNumber() + ") moved to " + nextStatus + ".");

        return Map.of("supplierId", supplierId, "previousStatus", old, "currentStatus", nextStatus);
    }

    @Transactional
    public Map<String, Object> mapSapVendorCode(AuthenticatedUser actor, UUID supplierId, String rawSystem, String rawCode) {
        String systemCode = (rawSystem == null || rawSystem.isBlank()) ? "SAP_S4_PROD" : rawSystem.trim().toUpperCase();
        String vendorCode = rawCode == null ? "" : rawCode.trim().toUpperCase();
        if (vendorCode.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Existing SAP Vendor Code is required");
        }
        SupplierEntity sup = requireSupplier(supplierId);
        if (!Set.of("APPROVED", "PENDING_SAP_MAPPING", "ACTIVE").contains(sup.getLifecycleStatus())) {
            throw new ApiException(HttpStatus.CONFLICT, "Supplier must be APPROVED before mapping an existing SAP Vendor Code");
        }
        sapMappingRepository.findBySapSystemCodeAndSapVendorCodeAndActiveTrue(systemCode, vendorCode)
                .filter(existing -> !existing.getSupplierId().equals(supplierId))
                .ifPresent(existing -> {
                    throw new ApiException(HttpStatus.CONFLICT, "SAP Vendor Code " + vendorCode + " is already mapped to another supplier");
                });

        sapMappingRepository.deactivateAllForSupplier(supplierId);

        SapVendorMappingEntity mapping = new SapVendorMappingEntity();
        mapping.setSupplierId(supplierId);
        mapping.setSapSystemCode(systemCode);
        mapping.setSapVendorCode(vendorCode);
        mapping.setActive(true);
        mapping.setMappedBy(actor.userId());
        mapping.setMappedByName(actor.fullName());
        sapMappingRepository.save(mapping);

        String old = sup.getLifecycleStatus();
        sup.setSapSystemCode(systemCode);
        sup.setSapVendorCode(vendorCode);
        sup.setLifecycleStatus("ACTIVE");
        sup.setUpdatedAt(Instant.now());
        supplierRepository.save(sup);

        recordHistory(supplierId, old, "ACTIVE", actor, actor.fullName(), "Mapped existing SAP Vendor Code " + vendorCode);
        auditService.recordSimple(actor, "SAP_VENDOR_MAPPED", "SUPPLIER", supplierId, supplierId, "SUCCESS", vendorCode);
        return Map.of("supplier", toSummaryMap(sup), "mapping", mapping);
    }

    @Transactional
    public Map<String, Object> changeStatus(AuthenticatedUser actor, UUID supplierId, String rawStatus, String reason) {
        String target = rawStatus == null ? "" : rawStatus.trim().toUpperCase();
        if (!Set.of("SUSPENDED", "ACTIVE").contains(target)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Status must be SUSPENDED or ACTIVE");
        }
        if (reason == null || reason.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Reason is required for supplier status change");
        }
        SupplierEntity sup = requireSupplier(supplierId);
        String old = sup.getLifecycleStatus();
        sup.setLifecycleStatus(target);
        sup.setUpdatedAt(Instant.now());
        supplierRepository.save(sup);
        recordHistory(supplierId, old, target, actor, actor.fullName(), reason.trim());
        auditService.recordSimple(actor, "SUPPLIER_" + target, "SUPPLIER", supplierId, supplierId, "SUCCESS", reason.trim());
        return Map.of("supplierId", supplierId, "previousStatus", old, "currentStatus", target);
    }

    private SupplierEntity requireSupplier(UUID id) {
        return supplierRepository.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Supplier not found"));
    }

    private void recordHistory(UUID supId, String oldS, String newS, AuthenticatedUser actor, String fallbackName, String reason) {
        SupplierStatusHistoryEntity h = new SupplierStatusHistoryEntity();
        h.setSupplierId(supId);
        h.setOldStatus(oldS);
        h.setNewStatus(newS);
        h.setChangedBy(actor != null ? actor.userId() : null);
        h.setChangedByName(actor != null ? actor.fullName() : fallbackName);
        h.setReason(reason);
        historyRepository.save(h);
    }

    private Map<String, Object> toSummaryMap(SupplierEntity s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("supplierId", s.getSupplierId());
        m.put("supplierNumber", s.getSupplierNumber());
        m.put("legalName", s.getLegalName());
        m.put("tradeName", s.getTradeName());
        m.put("supplierCategory", s.getSupplierCategory());
        m.put("msmeNumber", s.getMsmeNumber());
        m.put("gstin", s.getGstin());
        m.put("pan", s.getPan());
        m.put("lifecycleStatus", s.getLifecycleStatus());
        m.put("contactName", s.getContactName());
        m.put("email", s.getEmail());
        m.put("phone", s.getPhone());
        m.put("sapVendorCode", s.getSapVendorCode());
        m.put("sapSystemCode", s.getSapSystemCode());
        m.put("createdAt", s.getCreatedAt());
        m.put("updatedAt", s.getUpdatedAt());
        if (s.getAddress() != null) {
            m.put("address", Map.of(
                    "addressLine1", s.getAddress().getAddressLine1(),
                    "city", s.getAddress().getCity(),
                    "stateRegion", s.getAddress().getStateRegion() != null ? s.getAddress().getStateRegion() : "",
                    "postalCode", s.getAddress().getPostalCode() != null ? s.getAddress().getPostalCode() : "",
                    "countryCode", s.getAddress().getCountryCode()
            ));
        } else {
            m.put("address", null);
        }
        return m;
    }

    private String str(Object value) {
        if (!(value instanceof String s)) return null;
        String trimmed = s.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String upperOrNull(Object value) {
        String s = str(value);
        return s != null ? s.toUpperCase() : null;
    }
}
