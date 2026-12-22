package com.srm.erp.service;

import com.srm.erp.common.CorrelationIdFilter;
import com.srm.erp.domain.entity.AuditEventEntity;
import com.srm.erp.domain.repository.AuditEventRepository;
import com.srm.erp.security.AuthenticatedUser;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class AuditService {

    private final AuditEventRepository auditEventRepository;

    public AuditService(AuditEventRepository auditEventRepository) {
        this.auditEventRepository = auditEventRepository;
    }

    /**
     * Uses REQUIRES_NEW so failed or denied security events persist even when the outer transaction rolls back.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(
            AuthenticatedUser actor,
            String actorTypeOverride,
            String actionCode,
            String entityType,
            UUID entityId,
            UUID supplierId,
            UUID rfqId,
            UUID quotationId,
            UUID approvalRequestId,
            String outcome,
            String reason,
            Map<String, Object> changedFields
    ) {
        AuditEventEntity ev = new AuditEventEntity();
        ev.setActorUserId(actor != null ? actor.userId() : null);
        ev.setActorName(actor != null ? actor.fullName() : "Anonymous / Public");
        ev.setActorType(actorTypeOverride != null ? actorTypeOverride : (actor != null ? actor.primaryRole().name() : "PUBLIC"));
        ev.setEffectiveRoles(actor != null ? actor.roles().stream().map(Enum::name).sorted().toList() : List.of());
        ev.setActionCode(actionCode);
        ev.setEntityType(entityType);
        ev.setEntityId(entityId);
        ev.setSupplierId(supplierId);
        ev.setRfqId(rfqId);
        ev.setQuotationId(quotationId);
        ev.setApprovalRequestId(approvalRequestId);
        ev.setOutcome(outcome != null ? outcome : "SUCCESS");
        ev.setReason(reason);
        ev.setChangedFields(changedFields);
        ev.setCorrelationId(parseCorrelationId());
        auditEventRepository.save(ev);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordSimple(AuthenticatedUser actor, String actionCode, String entityType, UUID entityId, UUID supplierId, String outcome, String reason) {
        record(actor, null, actionCode, entityType, entityId, supplierId, null, null, null, outcome, reason, null);
    }

    private UUID parseCorrelationId() {
        String raw = MDC.get(CorrelationIdFilter.MDC_KEY);
        if (raw != null && !raw.isBlank()) {
            try {
                return UUID.fromString(raw);
            } catch (IllegalArgumentException ignored) {
                // fallback below
            }
        }
        return UUID.randomUUID();
    }
}
