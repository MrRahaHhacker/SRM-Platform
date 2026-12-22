package com.srm.erp.domain.repository;

import com.srm.erp.domain.entity.NotificationEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface NotificationRepository extends JpaRepository<NotificationEntity, UUID> {
    List<NotificationEntity> findByRecipientUserIdOrderByCreatedAtDesc(UUID recipientUserId);
    List<NotificationEntity> findAllByOrderByCreatedAtDesc();
    long countByRecipientUserIdAndDeliveryStatus(UUID recipientUserId, String deliveryStatus);
    long countByDeliveryStatus(String deliveryStatus);
}
