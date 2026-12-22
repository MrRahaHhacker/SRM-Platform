package com.srm.erp.controller;

import com.srm.erp.common.ApiException;
import com.srm.erp.common.ApiResponse;
import com.srm.erp.domain.entity.AuditEventEntity;
import com.srm.erp.domain.entity.NotificationEntity;
import com.srm.erp.domain.repository.AuditEventRepository;
import com.srm.erp.domain.repository.NotificationRepository;
import com.srm.erp.security.AuthenticatedUser;
import com.srm.erp.security.RoleCode;
import com.srm.erp.security.SecurityHelper;
import com.srm.erp.service.AuditService;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class AuditNotificationController {

    private final AuditEventRepository auditRepository;
    private final NotificationRepository notificationRepository;
    private final AuditService auditService;

    public AuditNotificationController(
            AuditEventRepository auditRepository,
            NotificationRepository notificationRepository,
            AuditService auditService
    ) {
        this.auditRepository = auditRepository;
        this.notificationRepository = notificationRepository;
        this.auditService = auditService;
    }

    @GetMapping("/audit-events")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','SRM_ADMIN','SUPPLIER_VERIFIER','PROCUREMENT_BUYER','PROCUREMENT_APPROVER','AUDITOR')")
    public ApiResponse<List<AuditEventEntity>> searchAudit(
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String outcome,
            @RequestParam(required = false) String entityType,
            @RequestParam(required = false) String q
    ) {
        List<AuditEventEntity> list = auditRepository.search(
                blankToNull(action), blankToNull(outcome), blankToNull(entityType), blankToNull(q)
        );
        return ApiResponse.ok("Audit events retrieved", list);
    }

    @PostMapping("/audit-events/export-log")
    @PreAuthorize("hasAnyRole('AUDITOR','SUPER_ADMIN','SRM_ADMIN')")
    public ApiResponse<Void> logExport() {
        auditService.recordSimple(SecurityHelper.requireCurrentUser(), "AUDIT_EXPORT_CSV", "AUDIT_EVENT", null, null, "SUCCESS", "Audited CSV export executed");
        return ApiResponse.ok("Export recorded", null);
    }

    @GetMapping("/notifications")
    public ApiResponse<List<NotificationEntity>> listNotifications() {
        AuthenticatedUser actor = SecurityHelper.requireCurrentUser();
        List<NotificationEntity> list = actor.hasAnyRole(RoleCode.SUPER_ADMIN, RoleCode.SRM_ADMIN)
                ? notificationRepository.findAllByOrderByCreatedAtDesc()
                : notificationRepository.findByRecipientUserIdOrderByCreatedAtDesc(actor.userId());
        return ApiResponse.ok("Notifications retrieved", list);
    }

    @PostMapping("/notifications/{notificationId}/retry")
    @PreAuthorize("hasAnyRole('SRM_ADMIN','SUPER_ADMIN')")
    @Transactional
    public ApiResponse<NotificationEntity> retryNotification(@PathVariable UUID notificationId) {
        NotificationEntity n = notificationRepository.findById(notificationId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Notification not found"));
        n.setRetryCount(n.getRetryCount() + 1);
        n.setDeliveryStatus("SENT");
        n.setSentAt(Instant.now());
        n = notificationRepository.save(n);
        auditService.recordSimple(SecurityHelper.requireCurrentUser(), "NOTIFICATION_RETRIED", "NOTIFICATION", notificationId, null, "SUCCESS", null);
        return ApiResponse.ok("Notification re-dispatched", n);
    }

    private String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }
}
