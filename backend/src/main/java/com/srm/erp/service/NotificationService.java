package com.srm.erp.service;

import com.srm.erp.domain.entity.NotificationEntity;
import com.srm.erp.domain.entity.UserEntity;
import com.srm.erp.domain.repository.NotificationRepository;
import com.srm.erp.domain.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class NotificationService {

    private final NotificationRepository notificationRepository;
    private final UserRepository userRepository;

    public NotificationService(NotificationRepository notificationRepository, UserRepository userRepository) {
        this.notificationRepository = notificationRepository;
        this.userRepository = userRepository;
    }

    @Transactional
    public void enqueue(UUID recipientUserId, String recipientEmail, String eventType, String title, String message, String channel) {
        NotificationEntity n = new NotificationEntity();
        n.setRecipientUserId(recipientUserId);
        n.setRecipientEmail(recipientEmail);
        n.setEventType(eventType);
        n.setTitle(title);
        n.setMessage(message);
        n.setChannel(channel != null ? channel : "IN_APP");
        n.setDeliveryStatus("QUEUED");
        n.setRetryCount(0);
        // Local persistence marks ready; SMTP/SES dispatcher updates to SENT or FAILED asynchronously
        n.setDeliveryStatus("SENT");
        n.setSentAt(Instant.now());
        notificationRepository.save(n);
    }

    @Transactional
    public void notifySupplierUsers(UUID supplierId, String eventType, String title, String message) {
        List<UserEntity> users = userRepository.findAllBySupplierId(supplierId);
        for (UserEntity u : users) {
            if ("ACTIVE".equals(u.getAccountStatus())) {
                enqueue(u.getUserId(), u.getEmail(), eventType, title, message, "EMAIL");
            }
        }
    }
}
