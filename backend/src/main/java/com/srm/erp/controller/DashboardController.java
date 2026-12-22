package com.srm.erp.controller;

import com.srm.erp.common.ApiResponse;
import com.srm.erp.domain.repository.AuditEventRepository;
import com.srm.erp.security.AuthenticatedUser;
import com.srm.erp.security.RoleCode;
import com.srm.erp.security.SecurityHelper;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/dashboard")
public class DashboardController {

    private final JdbcClient jdbc;
    private final AuditEventRepository auditRepository;

    public DashboardController(JdbcClient jdbc, AuditEventRepository auditRepository) {
        this.jdbc = jdbc;
        this.auditRepository = auditRepository;
    }

    @GetMapping("/summary")
    public ApiResponse<Map<String, Object>> summary() {
        AuthenticatedUser actor = SecurityHelper.requireCurrentUser();
        boolean supplierOnly = actor.isSupplierScopedOnly();
        boolean canSeeApprovals = actor.hasAnyRole(
                RoleCode.SUPER_ADMIN, RoleCode.SRM_ADMIN, RoleCode.PROCUREMENT_BUYER, RoleCode.PROCUREMENT_APPROVER, RoleCode.AUDITOR
        );
        boolean canSeeAudit = actor.hasAnyRole(
                RoleCode.SUPER_ADMIN, RoleCode.SRM_ADMIN, RoleCode.SUPPLIER_VERIFIER,
                RoleCode.PROCUREMENT_BUYER, RoleCode.PROCUREMENT_APPROVER, RoleCode.AUDITOR
        );

        long totalSuppliers;
        long activeSuppliers;
        long pendingVerification;
        long openRfqs;
        long totalRfqs;
        long quotationsCount;
        long awardsCount;

        if (supplierOnly && actor.supplierId() != null) {
            totalSuppliers = count("SELECT COUNT(*) FROM suppliers WHERE supplier_id = ?", actor.supplierId());
            activeSuppliers = count("SELECT COUNT(*) FROM suppliers WHERE supplier_id = ? AND lifecycle_status = 'ACTIVE'", actor.supplierId());
            pendingVerification = count("SELECT COUNT(*) FROM suppliers WHERE supplier_id = ? AND lifecycle_status IN ('SUBMITTED','UNDER_REVIEW','CORRECTION_REQUIRED')", actor.supplierId());
            totalRfqs = count("SELECT COUNT(DISTINCT r.rfq_id) FROM rfqs r JOIN rfq_invitations i ON i.rfq_id = r.rfq_id WHERE r.status <> 'DRAFT' AND i.supplier_id = ?", actor.supplierId());
            openRfqs = count("SELECT COUNT(DISTINCT r.rfq_id) FROM rfqs r JOIN rfq_invitations i ON i.rfq_id = r.rfq_id WHERE r.status IN ('PUBLISHED','INVITATIONS_SENT','QUOTATION_OPEN','EVALUATION','NEGOTIATION') AND i.supplier_id = ?", actor.supplierId());
            quotationsCount = count("SELECT COUNT(*) FROM quotations WHERE supplier_id = ?", actor.supplierId());
            awardsCount = count("SELECT COUNT(*) FROM awards WHERE supplier_id = ? AND award_status <> 'CANCELLED'", actor.supplierId());
        } else {
            totalSuppliers = count("SELECT COUNT(*) FROM suppliers");
            activeSuppliers = count("SELECT COUNT(*) FROM suppliers WHERE lifecycle_status = 'ACTIVE'");
            pendingVerification = count("SELECT COUNT(*) FROM suppliers WHERE lifecycle_status IN ('SUBMITTED','UNDER_REVIEW','CORRECTION_REQUIRED')");
            totalRfqs = count("SELECT COUNT(*) FROM rfqs");
            openRfqs = count("SELECT COUNT(*) FROM rfqs WHERE status IN ('PUBLISHED','INVITATIONS_SENT','QUOTATION_OPEN','EVALUATION','NEGOTIATION')");
            quotationsCount = count("SELECT COUNT(*) FROM quotations");
            awardsCount = canSeeApprovals ? count("SELECT COUNT(*) FROM awards") : 0L;
        }

        long pendingApprovals = canSeeApprovals ? count("SELECT COUNT(*) FROM approval_requests WHERE status = 'PENDING'") : 0L;
        long sapPirSynced = canSeeApprovals ? count("SELECT COUNT(*) FROM sap_integration_events WHERE status = 'SUCCESS'") : 0L;
        long failedNotifications = actor.hasAnyRole(RoleCode.SUPER_ADMIN, RoleCode.SRM_ADMIN)
                ? count("SELECT COUNT(*) FROM notifications WHERE delivery_status = 'FAILED'")
                : count("SELECT COUNT(*) FROM notifications WHERE recipient_user_id = ? AND delivery_status = 'FAILED'", actor.userId());

        Map<String, Long> breakdown = new LinkedHashMap<>();
        if (supplierOnly && actor.supplierId() != null) {
            jdbc.sql("SELECT lifecycle_status, COUNT(*) AS cnt FROM suppliers WHERE supplier_id = ? GROUP BY lifecycle_status")
                    .param(actor.supplierId())
                    .query((rs, rowNum) -> Map.entry(rs.getString("lifecycle_status"), rs.getLong("cnt")))
                    .list()
                    .forEach(e -> breakdown.put(e.getKey(), e.getValue()));
        } else {
            jdbc.sql("SELECT lifecycle_status, COUNT(*) AS cnt FROM suppliers GROUP BY lifecycle_status")
                    .query((rs, rowNum) -> Map.entry(rs.getString("lifecycle_status"), rs.getLong("cnt")))
                    .list()
                    .forEach(e -> breakdown.put(e.getKey(), e.getValue()));
        }

        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("totalSuppliers", totalSuppliers);
        metrics.put("activeSuppliers", activeSuppliers);
        metrics.put("pendingVerification", pendingVerification);
        metrics.put("openRfqs", openRfqs);
        metrics.put("totalRfqs", totalRfqs);
        metrics.put("quotationsCount", quotationsCount);
        metrics.put("pendingApprovals", pendingApprovals);
        metrics.put("awardsCount", awardsCount);
        metrics.put("sapPirSyncedCount", sapPirSynced);
        metrics.put("failedNotifications", failedNotifications);

        List<?> recentAudit = canSeeAudit
                ? auditRepository.findAll(PageRequest.of(0, 8)).getContent()
                : List.of();

        return ApiResponse.ok("Dashboard summary retrieved", Map.of(
                "metrics", metrics,
                "supplierStatusBreakdown", breakdown,
                "recentAudit", recentAudit
        ));
    }

    private long count(String sql, Object... params) {
        var spec = jdbc.sql(sql);
        for (Object p : params) {
            spec = spec.param(p);
        }
        Long value = spec.query(Long.class).single();
        return value != null ? value : 0L;
    }
}
