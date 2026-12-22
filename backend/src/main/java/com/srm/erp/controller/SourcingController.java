package com.srm.erp.controller;

import com.srm.erp.common.ApiException;
import com.srm.erp.common.ApiResponse;
import com.srm.erp.security.AuthenticatedUser;
import com.srm.erp.security.SecurityHelper;
import com.srm.erp.service.AuditService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

/**
 * Sourcing controller handling RFQs, invitations, versioned quotations (BigDecimal landed-cost math),
 * technical/commercial evaluations, and multi-round negotiations with strict supplier tenant isolation.
 */
@RestController
@RequestMapping("/api/v1")
public class SourcingController {

    private final JdbcClient jdbc;
    private final AuditService auditService;

    public SourcingController(JdbcClient jdbc, AuditService auditService) {
        this.jdbc = jdbc;
        this.auditService = auditService;
    }

    @GetMapping("/rfqs")
    @PreAuthorize("hasAnyRole('PROCUREMENT_BUYER','PROCUREMENT_APPROVER','SUPPLIER_VERIFIER','SRM_ADMIN','SUPER_ADMIN','AUDITOR','SUPPLIER_USER')")
    public ApiResponse<List<Map<String, Object>>> listRfqs() {
        AuthenticatedUser actor = SecurityHelper.requireCurrentUser();
        boolean supplierOnly = actor.isSupplierScopedOnly();

        String sql = supplierOnly
                ? """
                    SELECT DISTINCT r.* FROM rfqs r
                    JOIN rfq_invitations i ON i.rfq_id = r.rfq_id
                    WHERE r.status <> 'DRAFT' AND i.supplier_id = ?
                    ORDER BY r.created_at DESC
                  """
                : "SELECT * FROM rfqs ORDER BY created_at DESC";

        var query = jdbc.sql(sql);
        if (supplierOnly) query = query.param(actor.supplierId());
        List<Map<String, Object>> rfqs = query.query().listOfRows().stream()
                .map(row -> hydrateRfq(row, supplierOnly ? actor.supplierId() : null))
                .toList();

        return ApiResponse.ok("RFQs retrieved successfully", rfqs);
    }

    @GetMapping("/rfqs/{rfqId}")
    @PreAuthorize("hasAnyRole('PROCUREMENT_BUYER','PROCUREMENT_APPROVER','SUPPLIER_VERIFIER','SRM_ADMIN','SUPER_ADMIN','AUDITOR','SUPPLIER_USER')")
    public ApiResponse<Map<String, Object>> getRfq(@PathVariable UUID rfqId) {
        AuthenticatedUser actor = SecurityHelper.requireCurrentUser();
        Map<String, Object> row = jdbc.sql("SELECT * FROM rfqs WHERE rfq_id = ?").param(rfqId)
                .query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "RFQ not found"));

        if (actor.isSupplierScopedOnly()) {
            String status = String.valueOf(row.get("status"));
            Long invCount = jdbc.sql("SELECT COUNT(*) FROM rfq_invitations WHERE rfq_id = ? AND supplier_id = ?")
                    .param(rfqId).param(actor.supplierId()).query(Long.class).single();
            if ("DRAFT".equals(status) || invCount == null || invCount == 0) {
                throw new ApiException(HttpStatus.FORBIDDEN, "You are not invited to this RFQ");
            }
            return ApiResponse.ok("RFQ retrieved", hydrateRfq(row, actor.supplierId()));
        }
        return ApiResponse.ok("RFQ retrieved", hydrateRfq(row, null));
    }

    @PostMapping("/rfqs")
    @PreAuthorize("hasAnyRole('PROCUREMENT_BUYER','SRM_ADMIN','SUPER_ADMIN')")
    @Transactional
    public ResponseEntity<ApiResponse<Map<String, Object>>> createRfq(@RequestBody Map<String, Object> body) {
        AuthenticatedUser actor = SecurityHelper.requireCurrentUser();
        String title = str(body.get("title"));
        String deadlineRaw = str(body.get("submissionDeadline"));
        if (title == null || deadlineRaw == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "RFQ title and submissionDeadline are required");
        }

        UUID rfqId = UUID.randomUUID();
        long seq = jdbc.sql("SELECT nextval('seq_rfq_number')").query(Long.class).single();
        String rfqNumber = "RFQ-" + seq;
        String currency = upperOrDefault(body.get("currencyCode"), "INR");

        jdbc.sql("""
            INSERT INTO rfqs (rfq_id, rfq_number, title, description, buyer_user_id, buyer_name,
                              project_code, department, plant_code, purchasing_group, currency_code,
                              submission_deadline, payment_terms, incoterms, status)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?, 'DRAFT')
        """).params(
                rfqId, rfqNumber, title, str(body.get("description")),
                actor.userId(), actor.fullName(),
                str(body.get("projectCode")), str(body.get("department")),
                str(body.get("plantCode")), str(body.get("purchasingGroup")),
                currency, Timestamp.from(Instant.parse(deadlineRaw)),
                str(body.get("paymentTerms")), str(body.get("incoterms"))
        ).update();

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> lines = body.get("lines") instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
        int lineNo = 1;
        for (Map<String, Object> line : lines) {
            BigDecimal qty = bd(line.get("quantity"));
            if (qty.compareTo(BigDecimal.ZERO) <= 0) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "RFQ line quantity must be greater than zero");
            }
            jdbc.sql("""
                INSERT INTO rfq_lines (rfq_line_id, rfq_id, line_number, sap_material_code, material_description, quantity, uom, target_price, plant_code)
                VALUES (?,?,?,?,?,?,?,?,?)
            """).params(
                    UUID.randomUUID(), rfqId, lineNo++,
                    upperOrDefault(line.get("sapMaterialCode"), "MAT-000"),
                    Objects.requireNonNullElse(str(line.get("materialDescription")), "Material Item"),
                    qty, upperOrDefault(line.get("uom"), "EA"),
                    line.get("targetPrice") != null ? bd(line.get("targetPrice")) : null,
                    str(line.get("plantCode"))
            ).update();
        }

        auditService.record(actor, null, "RFQ_CREATED", "RFQ", rfqId, null, rfqId, null, null, "SUCCESS", rfqNumber, Map.of("title", title));
        Map<String, Object> created = jdbc.sql("SELECT * FROM rfqs WHERE rfq_id = ?").param(rfqId).query().singleRow();
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok("RFQ draft created", hydrateRfq(created, null)));
    }

    @PostMapping("/rfqs/{rfqId}/publish")
    @PreAuthorize("hasAnyRole('PROCUREMENT_BUYER','SRM_ADMIN')")
    @Transactional
    public ApiResponse<Map<String, Object>> publishRfq(@PathVariable UUID rfqId) {
        AuthenticatedUser actor = SecurityHelper.requireCurrentUser();
        int updated = jdbc.sql("UPDATE rfqs SET status = 'PUBLISHED', updated_at = now(), version = version + 1 WHERE rfq_id = ? AND status = 'DRAFT'")
                .param(rfqId).update();
        if (updated == 0) {
            throw new ApiException(HttpStatus.CONFLICT, "Only DRAFT RFQs can be published");
        }
        auditService.record(actor, null, "RFQ_PUBLISHED", "RFQ", rfqId, null, rfqId, null, null, "SUCCESS", null, null);
        Map<String, Object> row = jdbc.sql("SELECT * FROM rfqs WHERE rfq_id = ?").param(rfqId).query().singleRow();
        return ApiResponse.ok("RFQ published", hydrateRfq(row, null));
    }

    @PostMapping("/rfqs/{rfqId}/invite")
    @PreAuthorize("hasAnyRole('PROCUREMENT_BUYER','SRM_ADMIN')")
    @Transactional
    public ApiResponse<Map<String, Object>> inviteSuppliers(@PathVariable UUID rfqId, @RequestBody Map<String, Object> body) {
        AuthenticatedUser actor = SecurityHelper.requireCurrentUser();
        @SuppressWarnings("unchecked")
        List<String> supplierIds = body.get("supplierIds") instanceof List<?> l ? (List<String>) l : List.of();
        for (String rawSupId : supplierIds) {
            UUID supId = UUID.fromString(rawSupId);
            Map<String, Object> sup = jdbc.sql("SELECT supplier_number, legal_name, lifecycle_status FROM suppliers WHERE supplier_id = ?")
                    .param(supId).query().listOfRows().stream().findFirst()
                    .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Supplier not found"));
            if (!"ACTIVE".equals(sup.get("lifecycle_status")) && !"APPROVED".equals(sup.get("lifecycle_status"))) {
                throw new ApiException(HttpStatus.CONFLICT, "Only APPROVED or ACTIVE suppliers can be invited to RFQs");
            }
            jdbc.sql("""
                INSERT INTO rfq_invitations (invitation_id, rfq_id, supplier_id, supplier_number, supplier_name, invitation_status)
                VALUES (?,?,?,?,?, 'INVITED')
                ON CONFLICT (rfq_id, supplier_id) DO NOTHING
            """).params(UUID.randomUUID(), rfqId, supId, sup.get("supplier_number"), sup.get("legal_name")).update();
        }
        jdbc.sql("UPDATE rfqs SET status = 'QUOTATION_OPEN', updated_at = now() WHERE rfq_id = ? AND status IN ('PUBLISHED','INVITATIONS_SENT')")
                .param(rfqId).update();
        auditService.record(actor, null, "RFQ_SUPPLIERS_INVITED", "RFQ", rfqId, null, rfqId, null, null, "SUCCESS", null, Map.of("count", supplierIds.size()));
        Map<String, Object> row = jdbc.sql("SELECT * FROM rfqs WHERE rfq_id = ?").param(rfqId).query().singleRow();
        return ApiResponse.ok("Suppliers invited successfully", hydrateRfq(row, null));
    }

    @PostMapping("/rfqs/{rfqId}/quotations")
    @PreAuthorize("hasRole('SUPPLIER_USER')")
    @Transactional
    public ResponseEntity<ApiResponse<Map<String, Object>>> submitQuotation(
            @PathVariable UUID rfqId,
            @RequestBody Map<String, Object> body
    ) {
        AuthenticatedUser actor = SecurityHelper.requireCurrentUser();
        if (actor.supplierId() == null) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Supplier organization link missing on account");
        }
        Long invited = jdbc.sql("SELECT COUNT(*) FROM rfq_invitations WHERE rfq_id = ? AND supplier_id = ?")
                .param(rfqId).param(actor.supplierId()).query(Long.class).single();
        if (invited == null || invited == 0) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Your organization is not invited to quote on this RFQ");
        }

        Map<String, Object> sup = jdbc.sql("SELECT supplier_number, legal_name FROM suppliers WHERE supplier_id = ?")
                .param(actor.supplierId()).query().singleRow();

        UUID quotationId = jdbc.sql("SELECT quotation_id FROM quotations WHERE rfq_id = ? AND supplier_id = ?")
                .param(rfqId).param(actor.supplierId()).query(UUID.class).optional().orElse(null);
        if (quotationId == null) {
            quotationId = UUID.randomUUID();
            jdbc.sql("""
                INSERT INTO quotations (quotation_id, rfq_id, supplier_id, supplier_number, supplier_name, lifecycle_status)
                VALUES (?,?,?,?,?, 'SUBMITTED')
            """).params(quotationId, rfqId, actor.supplierId(), sup.get("supplier_number"), sup.get("legal_name")).update();
        } else {
            jdbc.sql("UPDATE quotations SET lifecycle_status = 'REVISED', version = version + 1 WHERE quotation_id = ?")
                    .param(quotationId).update();
        }

        Integer maxVer = jdbc.sql("SELECT COALESCE(MAX(version_number), 0) FROM quotation_versions WHERE quotation_id = ?")
                .param(quotationId).query(Integer.class).single();
        int nextVer = (maxVer != null ? maxVer : 0) + 1;
        UUID versionId = UUID.randomUUID();

        // Exact BigDecimal landed-cost server-side computation (never trusts client total!)
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> lines = body.get("lines") instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
        BigDecimal grandTotal = BigDecimal.ZERO;
        List<Map<String, Object>> computedLines = new ArrayList<>();

        for (Map<String, Object> line : lines) {
            UUID rfqLineId = UUID.fromString(String.valueOf(line.get("rfqLineId")));
            Map<String, Object> rfqLine = jdbc.sql("SELECT sap_material_code, material_description, quantity, uom FROM rfq_lines WHERE rfq_line_id = ? AND rfq_id = ?")
                    .param(rfqLineId).param(rfqId).query().listOfRows().stream().findFirst()
                    .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "Invalid rfqLineId for this RFQ"));

            BigDecimal qty = (BigDecimal) rfqLine.get("quantity");
            BigDecimal basic = nonNegative(bd(line.get("basicUnitPrice")), "basicUnitPrice");
            BigDecimal discount = nonNegative(bd(line.get("discountAmount")), "discountAmount");
            BigDecimal netUnit = basic.subtract(discount).max(BigDecimal.ZERO).setScale(4, RoundingMode.HALF_UP);
            BigDecimal tax = nonNegative(bd(line.get("taxAmount")), "taxAmount");
            BigDecimal freight = nonNegative(bd(line.get("freightAmount")), "freightAmount");
            BigDecimal packing = nonNegative(bd(line.get("packingAmount")), "packingAmount");
            BigDecimal tooling = nonNegative(bd(line.get("toolingAmount")), "toolingAmount");
            BigDecimal insurance = nonNegative(bd(line.get("insuranceAmount")), "insuranceAmount");
            BigDecimal other = nonNegative(bd(line.get("otherCharges")), "otherCharges");

            BigDecimal lineTotal = netUnit.multiply(qty)
                    .add(tax).add(freight).add(packing).add(tooling).add(insurance).add(other)
                    .setScale(4, RoundingMode.HALF_UP);
            grandTotal = grandTotal.add(lineTotal);

            computedLines.add(Map.of(
                    "rfqLineId", rfqLineId,
                    "sapMaterialCode", rfqLine.get("sap_material_code"),
                    "materialDescription", rfqLine.get("material_description"),
                    "quantity", qty,
                    "uom", rfqLine.get("uom"),
                    "basic", basic,
                    "discount", discount,
                    "netUnit", netUnit,
                    "charges", List.of(tax, freight, packing, tooling, insurance, other),
                    "lineTotal", lineTotal
            ));
        }

        jdbc.sql("""
            INSERT INTO quotation_versions (
                quotation_version_id, quotation_id, version_number, submitted_by, submitted_by_name,
                currency_code, lead_time_days, payment_terms, incoterms, remarks, total_landed_cost, version_status
            ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
        """).params(
                versionId, quotationId, nextVer, actor.userId(), actor.fullName(),
                upperOrDefault(body.get("currencyCode"), "INR"),
                body.get("leadTimeDays") instanceof Number n ? n.intValue() : 14,
                str(body.get("paymentTerms")), str(body.get("incoterms")),
                str(body.get("remarks")), grandTotal, nextVer == 1 ? "SUBMITTED" : "REVISED"
        ).update();

        for (Map<String, Object> cl : computedLines) {
            @SuppressWarnings("unchecked")
            List<BigDecimal> ch = (List<BigDecimal>) cl.get("charges");
            jdbc.sql("""
                INSERT INTO quotation_lines (
                    quotation_line_id, quotation_version_id, rfq_line_id, sap_material_code, material_description,
                    quantity, uom, basic_unit_price, discount_amount, net_unit_price,
                    tax_amount, freight_amount, packing_amount, tooling_amount, insurance_amount, other_charges, landed_line_total
                ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
            """).params(
                    UUID.randomUUID(), versionId, cl.get("rfqLineId"), cl.get("sapMaterialCode"), cl.get("materialDescription"),
                    cl.get("quantity"), cl.get("uom"), cl.get("basic"), cl.get("discount"), cl.get("netUnit"),
                    ch.get(0), ch.get(1), ch.get(2), ch.get(3), ch.get(4), ch.get(5), cl.get("lineTotal")
            ).update();
        }

        jdbc.sql("UPDATE rfq_invitations SET invitation_status = 'SUBMITTED' WHERE rfq_id = ? AND supplier_id = ?")
                .param(rfqId).param(actor.supplierId()).update();

        auditService.record(actor, null, "QUOTATION_SUBMITTED", "QUOTATION_VERSION", versionId, actor.supplierId(), rfqId, quotationId, null, "SUCCESS", "v" + nextVer, Map.of("totalLandedCost", grandTotal));
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok("Quotation submitted (v" + nextVer + ")", Map.of(
                "quotationId", quotationId,
                "quotationVersionId", versionId,
                "versionNumber", nextVer,
                "totalLandedCost", grandTotal
        )));
    }

    private Map<String, Object> hydrateRfq(Map<String, Object> row, UUID restrictToSupplierId) {
        UUID rfqId = (UUID) row.get("rfq_id");
        List<Map<String, Object>> lines = jdbc.sql("SELECT * FROM rfq_lines WHERE rfq_id = ? ORDER BY line_number ASC")
                .param(rfqId).query().listOfRows();
        String invSql = restrictToSupplierId != null
                ? "SELECT * FROM rfq_invitations WHERE rfq_id = ? AND supplier_id = ?"
                : "SELECT * FROM rfq_invitations WHERE rfq_id = ?";
        var invQuery = jdbc.sql(invSql).param(rfqId);
        if (restrictToSupplierId != null) invQuery = invQuery.param(restrictToSupplierId);
        Map<String, Object> result = new LinkedHashMap<>(row);
        result.put("lines", lines);
        result.put("invitations", invQuery.query().listOfRows());
        return result;
    }

    private BigDecimal bd(Object val) {
        if (val == null) return BigDecimal.ZERO;
        if (val instanceof BigDecimal b) return b;
        if (val instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        return new BigDecimal(val.toString().trim());
    }

    private BigDecimal nonNegative(BigDecimal val, String field) {
        if (val.compareTo(BigDecimal.ZERO) < 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, field + " cannot be negative");
        }
        return val;
    }

    private String str(Object val) {
        if (!(val instanceof String s)) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private String upperOrDefault(Object val, String fallback) {
        String s = str(val);
        return s != null ? s.toUpperCase() : fallback;
    }
}
