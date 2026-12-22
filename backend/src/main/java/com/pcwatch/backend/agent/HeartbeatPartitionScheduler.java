package com.pcwatch.backend.agent;

import com.pcwatch.backend.config.PcWatchProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

@Component
public class HeartbeatPartitionScheduler {

    private static final Logger log = LoggerFactory.getLogger(HeartbeatPartitionScheduler.class);

    private final AgentRepository agentRepository;
    private final PcWatchProperties properties;
    private final Clock clock;

    public HeartbeatPartitionScheduler(AgentRepository agentRepository,
                                       PcWatchProperties properties,
                                       Clock clock) {
        this.agentRepository = agentRepository;
        this.properties = properties;
        this.clock = clock;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void ensurePartitionsOnStartup() {
        ensurePartitions();
    }

    @Scheduled(cron = "0 5 0 * * *", zone = "UTC")
    public void ensurePartitionsDaily() {
        ensurePartitions();
    }

    @Scheduled(cron = "0 15 * * * *", zone = "UTC")
    public void pruneExpiredDedupRows() {
        int hours = properties.getRetention().getHeartbeatDedupHours();
        Instant cutoff = Instant.now(clock).minus(hours, ChronoUnit.HOURS);
        int deleted = agentRepository.pruneExpiredHeartbeatDedup(cutoff);
        if (deleted > 0) {
            log.info("Pruned {} expired pc_heartbeat_dedup rows older than {}h", deleted, hours);
        }
    }

    private void ensurePartitions() {
        try {
            int created = agentRepository.ensureHeartbeatPartitions(1, 14);
            if (created > 0) {
                log.info("Pre-created {} daily UTC pc_heartbeat partition(s)", created);
            }
        } catch (Exception ex) {
            log.error("Failed to pre-create daily UTC pc_heartbeat partitions", ex);
        }
    }
}
