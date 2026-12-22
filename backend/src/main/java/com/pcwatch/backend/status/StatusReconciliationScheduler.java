package com.pcwatch.backend.status;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class StatusReconciliationScheduler {

    private static final Logger log = LoggerFactory.getLogger(StatusReconciliationScheduler.class);

    private final HybridStatusService hybridStatusService;

    public StatusReconciliationScheduler(HybridStatusService hybridStatusService) {
        this.hybridStatusService = hybridStatusService;
    }

    @Scheduled(fixedDelay = 60_000L, initialDelay = 60_000L)
    public void reconcileStaleAndSleepingStates() {
        int processed = hybridStatusService.reconcileStaleAndSleepingStates();
        if (processed > 0) {
            log.debug("Reconciled hybrid status for {} stale/sleeping PC(s)", processed);
        }
    }
}
