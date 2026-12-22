package com.srm.erp.domain.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "audit_events")
public class AuditEventEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "audit_event_id")
    private UUID auditEventId;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt = Instant.now();

    @Column(name = "actor_user_id", updatable = false)
    private UUID actorUserId;

    @Column(name = "actor_name", nullable = false, length = 160, updatable = false)
    private String actorName;

    @Column(name = "actor_type", nullable = false, length = 60, updatable = false)
    private String actorType;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "effective_roles", nullable = false, columnDefinition = "jsonb", updatable = false)
    private List<String> effectiveRoles = List.of();

    @Column(name = "action_code", nullable = false, length = 80, updatable = false)
    private String actionCode;

    @Column(name = "entity_type", nullable = false, length = 60, updatable = false)
    private String entityType;

    @Column(name = "entity_id", updatable = false)
    private UUID entityId;

    @Column(name = "supplier_id", updatable = false)
    private UUID supplierId;

    @Column(name = "rfq_id", updatable = false)
    private UUID rfqId;

    @Column(name = "quotation_id", updatable = false)
    private UUID quotationId;

    @Column(name = "approval_request_id", updatable = false)
    private UUID approvalRequestId;

    @Column(name = "outcome", nullable = false, length = 16, updatable = false)
    private String outcome;

    @Column(name = "reason", length = 1000, updatable = false)
    private String reason;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "changed_fields", columnDefinition = "jsonb", updatable = false)
    private Map<String, Object> changedFields;

    @Column(name = "correlation_id", nullable = false, updatable = false)
    private UUID correlationId;

    public UUID getAuditEventId() { return auditEventId; }
    public Instant getOccurredAt() { return occurredAt; }
    public UUID getActorUserId() { return actorUserId; }
    public void setActorUserId(UUID actorUserId) { this.actorUserId = actorUserId; }
    public String getActorName() { return actorName; }
    public void setActorName(String actorName) { this.actorName = actorName; }
    public String getActorType() { return actorType; }
    public void setActorType(String actorType) { this.actorType = actorType; }
    public List<String> getEffectiveRoles() { return effectiveRoles; }
    public void setEffectiveRoles(List<String> effectiveRoles) { this.effectiveRoles = effectiveRoles; }
    public String getActionCode() { return actionCode; }
    public void setActionCode(String actionCode) { this.actionCode = actionCode; }
    public String getEntityType() { return entityType; }
    public void setEntityType(String entityType) { this.entityType = entityType; }
    public UUID getEntityId() { return entityId; }
    public void setEntityId(UUID entityId) { this.entityId = entityId; }
    public UUID getSupplierId() { return supplierId; }
    public void setSupplierId(UUID supplierId) { this.supplierId = supplierId; }
    public UUID getRfqId() { return rfqId; }
    public void setRfqId(UUID rfqId) { this.rfqId = rfqId; }
    public UUID getQuotationId() { return quotationId; }
    public void setQuotationId(UUID quotationId) { this.quotationId = quotationId; }
    public UUID getApprovalRequestId() { return approvalRequestId; }
    public void setApprovalRequestId(UUID approvalRequestId) { this.approvalRequestId = approvalRequestId; }
    public String getOutcome() { return outcome; }
    public void setOutcome(String outcome) { this.outcome = outcome; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
    public Map<String, Object> getChangedFields() { return changedFields; }
    public void setChangedFields(Map<String, Object> changedFields) { this.changedFields = changedFields; }
    public UUID getCorrelationId() { return correlationId; }
    public void setCorrelationId(UUID correlationId) { this.correlationId = correlationId; }
}
