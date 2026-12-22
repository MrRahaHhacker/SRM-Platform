package com.srm.erp.domain.repository;

import com.srm.erp.domain.entity.OutboxEventEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface OutboxEventRepository extends JpaRepository<OutboxEventEntity, UUID> {

    @Query("""
        SELECT o FROM OutboxEventEntity o
        WHERE o.status = 'PENDING' AND o.nextAttemptAt <= :now
        ORDER BY o.createdAt ASC
    """)
    List<OutboxEventEntity> findDueEvents(@Param("now") Instant now);
}
