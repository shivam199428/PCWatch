package com.pcwatch.backend;

import com.pcwatch.backend.auth.DepartmentAccessGuard;
import com.pcwatch.backend.config.PcWatchProperties;
import com.pcwatch.backend.ping.IcmpProbe;
import com.pcwatch.backend.ping.IcmpProbeResult;
import com.pcwatch.backend.ping.IcmpStatusClassifier;
import com.pcwatch.backend.ping.NativeIcmpProbe;
import com.pcwatch.backend.ping.NetworkStatus;
import com.pcwatch.backend.ping.PingDtos;
import com.pcwatch.backend.ping.PingMonitoringService;
import com.pcwatch.backend.ping.PingRepository;
import com.pcwatch.backend.status.HybridStatusService;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class IcmpMonitoringUnitTest {

    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-12-22T05:30:00Z"), ZoneOffset.UTC);

    @Test
    void classificationCoversAllSevenStatusesAcrossWindowsIcmpV4AndIcmpV6() {
        assertThat(IcmpStatusClassifier.classifyWindowsStatus(IcmpStatusClassifier.WIN_IP_SUCCESS, 12))
                .satisfies(r -> {
                    assertThat(r.status()).isEqualTo(NetworkStatus.REACHABLE);
                    assertThat(r.rttMs()).isEqualTo(12);
                });
        assertThat(IcmpStatusClassifier.classifyWindowsStatus(IcmpStatusClassifier.WIN_IP_REQ_TIMED_OUT, 0).status())
                .isEqualTo(NetworkStatus.TIMEOUT);
        assertThat(IcmpStatusClassifier.classifyWindowsStatus(IcmpStatusClassifier.WIN_IP_DEST_HOST_UNREACHABLE, 0).status())
                .isEqualTo(NetworkStatus.HOST_UNREACHABLE);
        assertThat(IcmpStatusClassifier.classifyWindowsStatus(IcmpStatusClassifier.WIN_IP_DEST_NET_UNREACHABLE, 0).status())
                .isEqualTo(NetworkStatus.NO_REPLY);
        assertThat(IcmpStatusClassifier.classifyWindowsStatus(IcmpStatusClassifier.WIN_IP_GENERAL_FAILURE, 0).status())
                .isEqualTo(NetworkStatus.PROBE_ERROR);

        // ICMPv4 explicit Type 3 Code 13 -> ICMP_BLOCKED; Type 3 Code 1 -> HOST_UNREACHABLE
        assertThat(IcmpStatusClassifier.classifyIcmpV4(0, 0, 5).status()).isEqualTo(NetworkStatus.REACHABLE);
        assertThat(IcmpStatusClassifier.classifyIcmpV4(3, 13, 0).status()).isEqualTo(NetworkStatus.ICMP_BLOCKED);
        assertThat(IcmpStatusClassifier.classifyIcmpV4(3, 1, 0).status()).isEqualTo(NetworkStatus.HOST_UNREACHABLE);
        assertThat(IcmpStatusClassifier.classifyIcmpV4(3, 0, 0).status()).isEqualTo(NetworkStatus.NO_REPLY);

        // ICMPv6 explicit Type 1 Code 1 -> ICMP_BLOCKED; Type 1 Code 3 -> HOST_UNREACHABLE; Type 129 -> REACHABLE
        assertThat(IcmpStatusClassifier.classifyIcmpV6(129, 0, 4).status()).isEqualTo(NetworkStatus.REACHABLE);
        assertThat(IcmpStatusClassifier.classifyIcmpV6(1, 1, 0).status()).isEqualTo(NetworkStatus.ICMP_BLOCKED);
        assertThat(IcmpStatusClassifier.classifyIcmpV6(1, 3, 0).status()).isEqualTo(NetworkStatus.HOST_UNREACHABLE);
        assertThat(IcmpStatusClassifier.classifyIcmpV6(1, 0, 0).status()).isEqualTo(NetworkStatus.NO_REPLY);
    }

    @Test
    void retrySucceedsAfterFirstFailureAndHandlesInvalidIp() {
        PingRepository repo = mock(PingRepository.class);
        PcWatchProperties props = new PcWatchProperties();
        props.getMonitoring().setPingTimeoutMs(500);
        props.getMonitoring().setPingRetries(1);

        AtomicInteger calls = new AtomicInteger(0);
        IcmpProbe flakyProbe = (addr, timeoutMs) -> calls.incrementAndGet() == 1
                ? IcmpProbeResult.of(NetworkStatus.TIMEOUT, 1, "first timed out")
                : IcmpProbeResult.reachable(18, 1);

        PingMonitoringService svc = new PingMonitoringService(
                repo, flakyProbe, new DepartmentAccessGuard(), mock(HybridStatusService.class), props, FIXED_CLOCK);

        PingDtos.PingObservation recovered = svc.probeWithRetry(
                new PingDtos.PingTarget(UUID.randomUUID(), null, "10.208.1.10"));
        assertThat(recovered.networkStatus()).isEqualTo(NetworkStatus.REACHABLE);
        assertThat(recovered.rttMs()).isEqualTo(18);
        assertThat(recovered.attemptsMade()).isEqualTo(2);

        PingDtos.PingObservation invalidIp = svc.probeWithRetry(
                new PingDtos.PingTarget(UUID.randomUUID(), null, "not-an-ip"));
        assertThat(invalidIp.networkStatus()).isEqualTo(NetworkStatus.PROBE_ERROR);
        assertThat(svc.availablePermits()).isEqualTo(100);
        svc.shutdown();
    }

    @Test
    void enforcesConcurrencyLimitIsolatesExceptionsReleasesPermitsAndPreventsOverlap() throws Exception {
        PingRepository repo = mock(PingRepository.class);
        PcWatchProperties props = new PcWatchProperties();
        props.getMonitoring().setPingMaxConcurrency(20);
        props.getMonitoring().setPingRetries(0);

        List<PingDtos.PingTarget> targets = new ArrayList<>();
        for (int i = 0; i < 120; i++) {
            targets.add(new PingDtos.PingTarget(UUID.randomUUID(), null, "10.208.2." + (i % 250 + 1)));
        }
        when(repo.findEligibleTargets()).thenReturn(targets);

        AtomicInteger active = new AtomicInteger(0);
        AtomicInteger maxActive = new AtomicInteger(0);
        AtomicInteger counter = new AtomicInteger(0);
        CountDownLatch startedLatch = new CountDownLatch(1);
        CountDownLatch releaseLatch = new CountDownLatch(1);

        IcmpProbe probe = (addr, timeoutMs) -> {
            int cur = active.incrementAndGet();
            maxActive.accumulateAndGet(cur, Math::max);
            startedLatch.countDown();
            try {
                releaseLatch.await(2, TimeUnit.SECONDS);
                if (counter.incrementAndGet() % 3 == 0) {
                    throw new IllegalStateException("simulated probe crash");
                }
                return IcmpProbeResult.reachable(5, 1);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return IcmpProbeResult.of(NetworkStatus.PROBE_ERROR, 1, "interrupted");
            } finally {
                active.decrementAndGet();
            }
        };

        List<PingDtos.PingObservation> persisted = new ArrayList<>();
        doAnswer(inv -> {
            persisted.addAll(inv.getArgument(0));
            return null;
        }).when(repo).persistObservations(anyList());

        PingMonitoringService svc = new PingMonitoringService(
                repo, probe, new DepartmentAccessGuard(), mock(HybridStatusService.class), props, FIXED_CLOCK);

        // Start cycle in background thread and verify overlapping cycle is skipped
        Thread cycleThread = Thread.ofVirtual().start(svc::runCycle);
        assertThat(startedLatch.await(2, TimeUnit.SECONDS)).isTrue();
        PingDtos.PingCycleSummary skipped = svc.runCycle();
        assertThat(skipped.totalTargets()).isZero();

        releaseLatch.countDown();
        cycleThread.join(5000);

        assertThat(maxActive.get()).isLessThanOrEqualTo(20);
        assertThat(persisted).hasSize(120);
        assertThat(persisted.stream().filter(o -> o.networkStatus() == NetworkStatus.REACHABLE).count()).isEqualTo(80);
        assertThat(persisted.stream().filter(o -> o.networkStatus() == NetworkStatus.PROBE_ERROR).count()).isEqualTo(40);
        assertThat(svc.availablePermits()).isEqualTo(20);
        assertThat(svc.isCycleRunning()).isFalse();
        svc.shutdown();
    }

    @Test
    void nativeIcmpProbeReachesLoopbackAndTimesOutTestNet() throws Exception {
        NativeIcmpProbe nativeProbe = new NativeIcmpProbe();

        IcmpProbeResult v4Loopback = nativeProbe.probeOnce(InetAddress.getByName("127.0.0.1"), 1000);
        assertThat(v4Loopback.status()).isEqualTo(NetworkStatus.REACHABLE);
        assertThat(v4Loopback.rttMs()).isNotNull().isGreaterThanOrEqualTo(0);

        // RFC 5737 TEST-NET-1 non-routable IP -> must not return REACHABLE
        IcmpProbeResult unroutable = nativeProbe.probeOnce(InetAddress.getByName("192.0.2.1"), 300);
        assertThat(unroutable.status()).isIn(
                NetworkStatus.TIMEOUT, NetworkStatus.NO_REPLY, NetworkStatus.HOST_UNREACHABLE, NetworkStatus.PROBE_ERROR);
    }
}
