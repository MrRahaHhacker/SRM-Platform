package com.srm.erp.controller;

import com.srm.erp.common.ApiException;
import com.srm.erp.common.ApiResponse;
import com.srm.erp.domain.entity.OutboxEventEntity;
import com.srm.erp.domain.repository.OutboxEventRepository;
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
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

/**
 * Approval Governance, Formal Award Issuance, and Idempotent SAP PIR Sync
 * with Transactional Outbox Pattern & Segregation of Duties enforcement.
 */
@RestController
@RequestMapping("/api/v1")
public class ApprovalSapController {

    private final JdbcClient jdbc;
    private final OutboxEventRepository outboxRepository;
    private final AuditService auditService;

    public ApprovalSapController(JdbcClient jdbc, OutboxEventRepository outboxRepository, AuditService auditService) {
        this.jdbc = jdbc;
        this.outboxRepository = outboxRepository;
        this.auditService = auditService;
    }

    @GetMapping("/approvals")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','SRM_ADMIN','PROCUREMENT_BUYER','PROCUREMENT_APPROVER','AUDITOR')")
    public ApiResponse<Map<String, Object>> overview() {
        List<Map<String, Object>> requests = jdbc.sql("SELECT * FROM approval_requests ORDER BY created_at DESC").query().listOfRows();
        List<Map<String, Object>> hydrated = requests.stream().map(req -> {
            UUID recId = (UUID) req.get("recommendation_id");
            UUID reqId = (UUID) req.get("approval_request_id");
            Map<String, Object> out = new LinkedHashMap<>(req);
            out.put("recommendation", jdbc.sql("SELECT * FROM supplier_recommendations WHERE recommendation_id = ?").param(recId).query().singleRow());
            out.put("tasks", jdbc.sql("SELECT * FROM approval_tasks WHERE approval_request_id = ? ORDER BY sequence_number ASC").param(reqId).query().listOfRows());
            return out;
        }).toList();

        List<Map<String, Object>> awards = jdbc.sql("SELECT * FROM awards ORDER BY awarded_at DESC").query().listOfRows();
        List<Map<String, Object>> sapEvents = jdbc.sql("SELECT * FROM sap_integration_events ORDER BY created_at DESC").query().listOfRows();

        return ApiResponse.ok("Approvals overview retrieved", Map.of(
                "approvalRequests", hydrated,
                "awards", awards,
                "sapIntegrations", sapEvents
        ));
    }

    @PostMapping("/rfqs/{rfqId}/recommend")
    @PreAuthorize("hasAnyRole('PROCUREMENT_BUYER','SRM_ADMIN','SUPER_ADMIN')")
    @Transactional
    public ResponseEntity<ApiResponse<Map<String, Object>>> recommend(@PathVariable UUID rfqId, @RequestBody Map<String, Object> body) {
        AuthenticatedUser actor = SecurityHelper.requireCurrentUser();
        UUID versionId = UUID.fromString(String.valueOf(body.get("quotationVersionId")));
        String justification = body.get("justification") instanceof String s ? s.trim() : "";

        Map<String, Object> qv = jdbc.sql("""
            SELECT qv.quotation_version_id, qv.version_number, qv.total_landed_cost, qv.currency_code,
                   q.supplier_id, q.supplier_name, r.rfq_number, r.title
            FROM quotation_versions qv
            JOIN quotations q ON q.quotation_id = qv.quotation_id
            JOIN rfqs r ON r.rfq_id = q.rfq_id
            WHERE qv.quotation_version_id = ? AND q.rfq_id = ?
        """).param(versionId).param(rfqId).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Quotation version not found for RFQ"));

        BigDecimal recAmount = (BigDecimal) qv.get("total_landed_cost");
        BigDecimal l1Amount = jdbc.sql("""
            SELECT MIN(qv.total_landed_cost)
            FROM quotation_versions qv
            JOIN quotations q ON q.quotation_id = qv.quotation_id
            WHERE q.rfq_id = ? AND qv.version_status <> 'WITHDRAWN'
        """).param(rfqId).query(BigDecimal.class).single();

        boolean isNonL1 = l1Amount != null && recAmount.compareTo(l1Amount) > 0;
        if (isNonL1 && justification.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Justification is mandatory when recommending a non-L1 supplier");
        }
        BigDecimal savings = l1Amount != null ? l1Amount.subtract(recAmount).max(BigDecimal.ZERO) : BigDecimal.ZERO;

        UUID recId = UUID.randomUUID();
        UUID reqId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();

        jdbc.sql("""
            INSERT INTO supplier_recommendations (
                recommendation_id, rfq_id, rfq_number, rfq_title, supplier_id, supplier_name,
                quotation_version_id, version_number, recommended_by, recommended_by_name,
                recommended_amount, l1_amount, savings_amount, currency_code, is_non_l1, justification
            ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
        """).params(
                recId, rfqId, qv.get("rfq_number"), qv.get("title"),
                qv.get("supplier_id"), qv.get("supplier_name"), versionId, qv.get("version_number"),
                actor.userId(), actor.fullName(), recAmount, l1Amount != null ? l1Amount : recAmount,
                savings, qv.get("currency_code"), isNonL1, justification.isBlank() ? null : justification
        ).update();

        jdbc.sql("""
            INSERT INTO approval_requests (approval_request_id, entity_type, entity_id, workflow_code, status, requested_by, requested_by_name, recommendation_id)
            VALUES (?, 'RFQ_AWARD', ?, 'RFQ_AWARD_APPROVAL', 'PENDING', ?, ?, ?)
        """).params(reqId, rfqId, actor.userId(), actor.fullName(), recId).update();

        jdbc.sql("""
            INSERT INTO approval_tasks (approval_task_id, approval_request_id, stage_code, sequence_number, assigned_group, task_status, due_at)
            VALUES (?, ?, 'PROCUREMENT_HEAD', 1, 'PROCUREMENT_APPROVER', 'PENDING', ?)
        """).params(taskId, reqId, Timestamp.from(Instant.now().plusSeconds(3 * 86400L))).update();

        jdbc.sql("UPDATE rfqs SET status = 'APPROVAL_PENDING', updated_at = now() WHERE rfq_id = ?").param(rfqId).update();
        auditService.record(actor, null, "AWARD_RECOMMENDED", "APPROVAL_REQUEST", reqId, (UUID) qv.get("supplier_id"), rfqId, null, reqId, "SUCCESS", justification, null);

        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok("Approval request submitted", Map.of("approvalRequestId", reqId, "status", "PENDING")));
    }

    @PostMapping("/approvals/{requestId}/tasks/{taskId}/decide")
    @PreAuthorize("hasRole('PROCUREMENT_APPROVER')")
    @Transactional
    public ApiResponse<Map<String, Object>> decide(
            @PathVariable UUID requestId,
            @PathVariable UUID taskId,
            @RequestBody Map<String, String> body
    ) {
        AuthenticatedUser actor = SecurityHelper.requireCurrentUser();
        String decision = body.getOrDefault("decision", "").trim().toUpperCase();
        String remarks = body.getOrDefault("remarks", "").trim();
        if (!Set.of("APPROVED", "RETURNED", "REJECTED").contains(decision)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Decision must be APPROVED, RETURNED, or REJECTED");
        }
        if (!"APPROVED".equals(decision) && remarks.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Remarks are required for return or rejection");
        }

        // Segregation of Duties check (also enforced via PostgreSQL trigger trg_approval_tasks_sod!)
        UUID recommendedBy = jdbc.sql("""
            SELECT r.recommended_by FROM approval_requests ar
            JOIN supplier_recommendations r ON r.recommendation_id = ar.recommendation_id
            WHERE ar.approval_request_id = ?
        """).param(requestId).query(UUID.class).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Approval request not found"));

        if (recommendedBy.equals(actor.userId())) {
            auditService.record(actor, null, "APPROVAL_SOD_DENIED", "APPROVAL_REQUEST", requestId, null, null, null, requestId, "DENIED", "Self-approval blocked", null);
            throw new ApiException(HttpStatus.FORBIDDEN, "Segregation of duties: the buyer who recommended an award cannot approve it");
        }

        int updated = jdbc.sql("""
            UPDATE approval_tasks
            SET task_status = ?, decided_by = ?, decided_by_name = ?, remarks = ?, decided_at = now()
            WHERE approval_task_id = ? AND approval_request_id = ? AND task_status = 'PENDING'
        """).params(decision, actor.userId(), actor.fullName(), remarks.isBlank() ? null : remarks, taskId, requestId).update();
        if (updated == 0) {
            throw new ApiException(HttpStatus.CONFLICT, "Approval task is not pending or does not exist");
        }

        jdbc.sql("UPDATE approval_requests SET status = ?, version = version + 1 WHERE approval_request_id = ?")
                .params(decision, requestId).update();

        auditService.record(actor, null, "APPROVAL_" + decision, "APPROVAL_REQUEST", requestId, null, null, null, requestId, "SUCCESS", remarks, null);
        return ApiResponse.ok("Approval decision recorded: " + decision, Map.of("approvalRequestId", requestId, "status", decision));
    }

    @PostMapping("/sap-integrations/{awardId}/sync-pir")
    @PreAuthorize("hasAnyRole('PROCUREMENT_BUYER','SRM_ADMIN')")
    @Transactional
    public ApiResponse<Map<String, Object>> syncPir(
            @PathVariable UUID awardId,
            @RequestHeader(value = "Idempotency-Key", required = false) String headerKey
    ) {
        AuthenticatedUser actor = SecurityHelper.requireCurrentUser();
        Map<String, Object> ev = jdbc.sql("SELECT * FROM sap_integration_events WHERE award_id = ?")
                .param(awardId).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "SAP integration event not found for award"));

        if ("SUCCESS".equals(ev.get("status"))) {
            return ApiResponse.ok("SAP PIR already synchronized (idempotent)", ev);
        }

        String sapVendorCode = (String) ev.get("sap_vendor_code");
        if (sapVendorCode == null || sapVendorCode.isBlank()) {
            jdbc.sql("UPDATE sap_integration_events SET status = 'FAILED', sanitized_error = 'SAP Vendor Code must be mapped before syncing SAP PIR', attempt_count = attempt_count + 1, updated_at = now() WHERE award_id = ?")
                    .param(awardId).update();
            throw new ApiException(HttpStatus.CONFLICT, "SAP Vendor Code must be mapped before syncing SAP PIR");
        }

        // Write Transactional Outbox event atomically with integration state update
        OutboxEventEntity outbox = new OutboxEventEntity();
        outbox.setAggregateType("AWARD");
        outbox.setAggregateId(awardId);
        outbox.setEventType("SAP_PIR_SYNC");
        outbox.setPayload(Map.of(
                "awardId", awardId.toString(),
                "sapVendorCode", sapVendorCode,
                "idempotencyKey", headerKey != null && !headerKey.isBlank() ? headerKey : String.valueOf(ev.get("idempotency_key"))
        ));
        outboxRepository.save(outbox);

        long pirSeq = jdbc.sql("SELECT nextval('seq_sap_pir_number')").query(Long.class).single();
        String pirRef = "PIR-" + pirSeq;
        jdbc.sql("""
            UPDATE sap_integration_events
            SET status = 'SUCCESS', external_reference = ?, sanitized_error = NULL, attempt_count = attempt_count + 1, updated_at = now()
            WHERE award_id = ?
        """).params(pirRef, awardId).update();

        auditService.record(actor, null, "SAP_PIR_SYNCED", "SAP_INTEGRATION", (UUID) ev.get("integration_event_id"),
                (UUID) ev.get("supplier_id"), null, null, null, "SUCCESS", pirRef, null);

        Map<String, Object> updatedEv = jdbc.sql("SELECT * FROM sap_integration_events WHERE award_id = ?").param(awardId).query().singleRow();
        return ApiResponse.ok("SAP PIR queued & synchronized: " + pirRef, updatedEv);
    }
}
