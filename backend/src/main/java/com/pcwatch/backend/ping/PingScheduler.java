package com.pcwatch.backend.ping;

import com.pcwatch.backend.config.PcWatchProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

@Component
public class PingScheduler {

    private static final Logger log = LoggerFactory.getLogger(PingScheduler.class);

    private final PingRepository pingRepository;
    private final PingMonitoringService pingMonitoringService;
    private final PcWatchProperties properties;

    public PingScheduler(PingRepository pingRepository,
                         PingMonitoringService pingMonitoringService,
                         PcWatchProperties properties) {
        this.pingRepository = pingRepository;
        this.pingMonitoringService = pingMonitoringService;
        this.properties = properties;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void ensurePartitionsOnStartup() {
        ensurePartitions();
    }

    @Scheduled(cron = "0 5 0 * * *", zone = "UTC")
    public void ensurePartitionsDaily() {
        ensurePartitions();
    }

    @Scheduled(
            fixedDelayString = "${pcwatch.monitoring.ping-interval-sec:120}",
            initialDelay = 120L,
            timeUnit = TimeUnit.SECONDS
    )
    public void scheduledPingCycle() {
        if (!properties.getMonitoring().isPingEnabled()) {
            return;
        }
        pingMonitoringService.runCycle();
    }

    private void ensurePartitions() {
        try {
            int created = pingRepository.ensurePingPartitions(1, 14);
            if (created > 0) {
                log.info("Pre-created {} daily UTC pc_ping_history partition(s)", created);
            }
        } catch (Exception ex) {
            log.error("Failed to pre-create daily UTC pc_ping_history partitions", ex);
        }
    }
}
