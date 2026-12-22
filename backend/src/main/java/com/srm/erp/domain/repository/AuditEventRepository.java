package com.srm.erp.domain.repository;

import com.srm.erp.domain.entity.AuditEventEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface AuditEventRepository extends JpaRepository<AuditEventEntity, UUID> {

    @Query("""
        SELECT a FROM AuditEventEntity a
        WHERE (:action IS NULL OR LOWER(a.actionCode) LIKE LOWER(CONCAT('%', :action, '%')))
          AND (:outcome IS NULL OR a.outcome = :outcome)
          AND (:entityType IS NULL OR a.entityType = :entityType)
          AND (:q IS NULL OR LOWER(a.actorName) LIKE LOWER(CONCAT('%', :q, '%'))
               OR LOWER(a.actionCode) LIKE LOWER(CONCAT('%', :q, '%'))
               OR LOWER(COALESCE(a.reason, '')) LIKE LOWER(CONCAT('%', :q, '%')))
        ORDER BY a.occurredAt DESC
    """)
    List<AuditEventEntity> search(
            @Param("action") String action,
            @Param("outcome") String outcome,
            @Param("entityType") String entityType,
            @Param("q") String q
    );
}
