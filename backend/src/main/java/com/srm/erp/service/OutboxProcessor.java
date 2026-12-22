package com.srm.erp.service;

import com.srm.erp.domain.entity.OutboxEventEntity;
import com.srm.erp.domain.repository.OutboxEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.InetAddress;
import java.net.URI;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Transactional Outbox worker polling pending integration events with exponential backoff
 * and strict outbound host allowlisting to prevent SSRF when SAP integration is enabled.
 */
@Service
public class OutboxProcessor {

    private static final Logger log = LoggerFactory.getLogger(OutboxProcessor.class);
    private static final int MAX_ATTEMPTS = 5;

    private final OutboxEventRepository outboxRepository;
    private final boolean sapEnabled;
    private final String sapBaseUrl;
    private final Set<String> allowedHosts;

    public OutboxProcessor(
            OutboxEventRepository outboxRepository,
            @Value("${srm.sap.enabled:false}") boolean sapEnabled,
            @Value("${srm.sap.base-url:}") String sapBaseUrl,
            @Value("${srm.sap.allowed-hosts:}") String allowedHostsCsv
    ) {
        this.outboxRepository = outboxRepository;
        this.sapEnabled = sapEnabled;
        this.sapBaseUrl = sapBaseUrl;
        this.allowedHosts = Arrays.stream(allowedHostsCsv.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(String::toLowerCase)
                .collect(Collectors.toUnmodifiableSet());
    }

    @Scheduled(fixedDelayString = "${srm.outbox.poll-ms:30000}")
    @Transactional
    public void processPending() {
        List<OutboxEventEntity> due = outboxRepository.findDueEvents(Instant.now());
        for (OutboxEventEntity ev : due) {
            try {
                dispatch(ev);
                ev.setStatus("SENT");
                ev.setProcessedAt(Instant.now());
                ev.setLastError(null);
            } catch (Exception ex) {
                int attempts = ev.getAttempts() + 1;
                ev.setAttempts(attempts);
                ev.setLastError(ex.getMessage() != null ? ex.getMessage().substring(0, Math.min(500, ex.getMessage().length())) : "Dispatch failed");
                if (attempts >= MAX_ATTEMPTS) {
                    ev.setStatus("DEAD_LETTER");
                    log.error("Outbox event {} moved to DEAD_LETTER after {} attempts", ev.getOutboxId(), attempts);
                } else {
                    long backoffSeconds = (long) Math.pow(2, attempts) * 15L;
                    ev.setNextAttemptAt(Instant.now().plusSeconds(backoffSeconds));
                }
            }
            outboxRepository.save(ev);
        }
    }

    private void dispatch(OutboxEventEntity ev) {
        if ("SAP_PIR_SYNC".equals(ev.getEventType()) && sapEnabled) {
            validateOutboundSapUrl(sapBaseUrl);
            // Wire SAP S/4HANA OData / RFC client call here using credentials from env/Secret Manager
            log.info("Validated SAP outbound target for outbox event {}", ev.getOutboxId());
            return;
        }
        log.debug("Processed outbox event {} ({})", ev.getOutboxId(), ev.getEventType());
    }

    public void validateOutboundSapUrl(String rawUrl) {
        URI uri = URI.create(rawUrl);
        String scheme = uri.getScheme();
        if (!"https".equalsIgnoreCase(scheme)) {
            throw new IllegalStateException("SAP outbound URL must use HTTPS");
        }
        String host = uri.getHost();
        if (host == null || !allowedHosts.contains(host.toLowerCase())) {
            throw new IllegalStateException("SAP outbound host is not in the configured allowlist");
        }
        try {
            InetAddress addr = InetAddress.getByName(host);
            if (addr.isLoopbackAddress() || addr.isLinkLocalAddress() || addr.isSiteLocalAddress() || addr.isAnyLocalAddress()) {
                throw new IllegalStateException("SAP outbound host resolves to a restricted private/loopback address");
            }
        } catch (java.net.UnknownHostException ex) {
            throw new IllegalStateException("Unable to resolve SAP outbound host", ex);
        }
    }
}
