package com.pcwatch.backend.ping;

import com.pcwatch.backend.auth.DepartmentAccessGuard;
import com.pcwatch.backend.auth.PcWatchPrincipal;
import com.pcwatch.backend.common.exception.ResourceNotFoundException;
import com.pcwatch.backend.config.PcWatchProperties;
import com.pcwatch.backend.status.HybridStatusService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.InetAddress;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class PingMonitoringService {

    private static final Logger log = LoggerFactory.getLogger(PingMonitoringService.class);

    private final PingRepository pingRepository;
    private final IcmpProbe icmpProbe;
    private final DepartmentAccessGuard departmentAccessGuard;
    private final HybridStatusService hybridStatusService;
    private final PcWatchProperties properties;
    private final Clock clock;
    private final Semaphore concurrencyLimiter;
    private final AtomicBoolean cycleRunning = new AtomicBoolean(false);
    private final ExecutorService virtualExecutor = Executors.newVirtualThreadPerTaskExecutor();

    public PingMonitoringService(PingRepository pingRepository,
                                 IcmpProbe icmpProbe,
                                 DepartmentAccessGuard departmentAccessGuard,
                                 HybridStatusService hybridStatusService,
                                 PcWatchProperties properties,
                                 Clock clock) {
        this.pingRepository = pingRepository;
        this.icmpProbe = icmpProbe;
        this.departmentAccessGuard = departmentAccessGuard;
        this.hybridStatusService = hybridStatusService;
        this.properties = properties;
        this.clock = clock;
        this.concurrencyLimiter = new Semaphore(properties.getMonitoring().getPingMaxConcurrency(), true);
    }

    @PreDestroy
    public void shutdown() {
        virtualExecutor.shutdownNow();
    }

    public PingDtos.PingCycleSummary runCycle() {
        if (!cycleRunning.compareAndSet(false, true)) {
            log.warn("Skipping ICMP ping cycle because previous cycle is still running");
            return new PingDtos.PingCycleSummary(0, 0, 0, 0, 0, 0, 0L);
        }
        long startNs = System.nanoTime();
        try {
            List<PingDtos.PingTarget> targets = pingRepository.findEligibleTargets();
            if (targets.isEmpty()) {
                return new PingDtos.PingCycleSummary(0, 0, 0, 0, 0, 0, 0L);
            }

            List<Future<PingDtos.PingObservation>> futures = new ArrayList<>(targets.size());
            for (PingDtos.PingTarget target : targets) {
                futures.add(virtualExecutor.submit(() -> probeTargetBounded(target)));
            }

            List<PingDtos.PingObservation> observations = new ArrayList<>(targets.size());
            for (int i = 0; i < targets.size(); i++) {
                PingDtos.PingTarget target = targets.get(i);
                try {
                    observations.add(futures.get(i).get());
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    observations.add(new PingDtos.PingObservation(
                            target.pcId(), target.ipAddress(), Instant.now(clock).truncatedTo(ChronoUnit.MICROS),
                            NetworkStatus.PROBE_ERROR, null, 1, "Probe interrupted"));
                } catch (ExecutionException ex) {
                    observations.add(new PingDtos.PingObservation(
                            target.pcId(), target.ipAddress(), Instant.now(clock).truncatedTo(ChronoUnit.MICROS),
                            NetworkStatus.PROBE_ERROR, null, 1, "Probe execution failed: " + ex.getCause().getMessage()));
                }
            }

            pingRepository.persistObservations(observations);
            hybridStatusService.recalculateForPcs(observations.stream().map(PingDtos.PingObservation::pcId).toList());
            long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
            PingDtos.PingCycleSummary summary = summarize(observations, elapsedMs);
            log.info("ICMP ping cycle completed: targets={} reachable={} timeout/noReply={} unreachable={} blocked={} probeError={} elapsedMs={}",
                    summary.totalTargets(), summary.reachableCount(), summary.timeoutOrNoReplyCount(),
                    summary.unreachableCount(), summary.blockedCount(), summary.probeErrorCount(), summary.elapsedMs());
            return summary;
        } finally {
            cycleRunning.set(false);
        }
    }

    public PingDtos.PingObservation probeSinglePc(PcWatchPrincipal principal, UUID pcId) {
        PingDtos.PingTarget target = pingRepository.findTargetByPcId(pcId)
                .orElseThrow(() -> new ResourceNotFoundException("Active PC not found: " + pcId));
        departmentAccessGuard.assertCanAccessDepartment(principal, target.departmentId());
        if (target.ipAddress() == null || target.ipAddress().isBlank()) {
            return new PingDtos.PingObservation(
                    pcId, null, Instant.now(clock).truncatedTo(ChronoUnit.MICROS),
                    NetworkStatus.UNKNOWN, null, 1, "PC has no configured IP address");
        }
        PingDtos.PingObservation obs = probeTargetBounded(target);
        pingRepository.persistObservations(List.of(obs));
        hybridStatusService.recalculateForPc(pcId);
        return obs;
    }

    public List<PingDtos.PingHistoryEntry> getHistoryForPc(PcWatchPrincipal principal, UUID pcId, int limit) {
        PingDtos.PingTarget target = pingRepository.findTargetByPcId(pcId)
                .orElseThrow(() -> new ResourceNotFoundException("Active PC not found: " + pcId));
        departmentAccessGuard.assertCanAccessDepartment(principal, target.departmentId());
        return pingRepository.listHistoryForPc(pcId, limit);
    }

    public PingDtos.PingObservation probeTargetBounded(PingDtos.PingTarget target) {
        boolean acquired = false;
        try {
            concurrencyLimiter.acquire();
            acquired = true;
            return probeWithRetry(target);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new PingDtos.PingObservation(
                    target.pcId(), target.ipAddress(), Instant.now(clock).truncatedTo(ChronoUnit.MICROS),
                    NetworkStatus.PROBE_ERROR, null, 1, "Interrupted waiting for probe permit");
        } catch (Exception ex) {
            return new PingDtos.PingObservation(
                    target.pcId(), target.ipAddress(), Instant.now(clock).truncatedTo(ChronoUnit.MICROS),
                    NetworkStatus.PROBE_ERROR, null, 1, "Unexpected probe error: " + ex.getMessage());
        } finally {
            if (acquired) {
                concurrencyLimiter.release();
            }
        }
    }

    public PingDtos.PingObservation probeWithRetry(PingDtos.PingTarget target) {
        Instant probedAt = Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
        InetAddress addr;
        try {
            // Numeric IP literal only (never DNS-resolve untrusted hostnames)
            addr = InetAddress.getByAddress(InetAddress.getByName(target.ipAddress()).getAddress());
        } catch (Exception ex) {
            return new PingDtos.PingObservation(
                    target.pcId(), target.ipAddress(), probedAt,
                    NetworkStatus.PROBE_ERROR, null, 1, "Invalid IP address: " + ex.getMessage());
        }

        int timeoutMs = properties.getMonitoring().getPingTimeoutMs();
        int retries = properties.getMonitoring().getPingRetries();

        IcmpProbeResult first = safeProbeOnce(addr, timeoutMs);
        IcmpProbeResult finalResult = first;
        if (first.status() != NetworkStatus.REACHABLE && retries > 0) {
            IcmpProbeResult retry = safeProbeOnce(addr, timeoutMs);
            finalResult = IcmpStatusClassifier.combineAttempts(first, retry);
        }

        return new PingDtos.PingObservation(
                target.pcId(),
                target.ipAddress(),
                probedAt,
                finalResult.status(),
                finalResult.rttMs(),
                finalResult.attemptsMade(),
                finalResult.diagnosticError()
        );
    }

    private IcmpProbeResult safeProbeOnce(InetAddress addr, int timeoutMs) {
        try {
            IcmpProbeResult res = icmpProbe.probeOnce(addr, timeoutMs);
            return res != null ? res : IcmpProbeResult.of(NetworkStatus.UNKNOWN, 1, "Null probe result");
        } catch (Exception ex) {
            return IcmpProbeResult.of(NetworkStatus.PROBE_ERROR, 1, "Probe exception: " + ex.getMessage());
        }
    }

    public int availablePermits() {
        return concurrencyLimiter.availablePermits();
    }

    public boolean isCycleRunning() {
        return cycleRunning.get();
    }

    private static PingDtos.PingCycleSummary summarize(List<PingDtos.PingObservation> list, long elapsedMs) {
        int reachable = 0, timeoutOrNoReply = 0, unreachable = 0, blocked = 0, probeError = 0;
        for (PingDtos.PingObservation obs : list) {
            switch (obs.networkStatus()) {
                case REACHABLE -> reachable++;
                case TIMEOUT, NO_REPLY -> timeoutOrNoReply++;
                case HOST_UNREACHABLE -> unreachable++;
                case ICMP_BLOCKED -> blocked++;
                case PROBE_ERROR, UNKNOWN -> probeError++;
            }
        }
        return new PingDtos.PingCycleSummary(
                list.size(), reachable, timeoutOrNoReply, unreachable, blocked, probeError, elapsedMs);
    }
}
