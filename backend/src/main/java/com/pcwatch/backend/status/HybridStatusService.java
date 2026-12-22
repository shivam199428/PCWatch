package com.pcwatch.backend.status;

import com.pcwatch.backend.agent.AgentDtos;
import com.pcwatch.backend.auth.DepartmentAccessGuard;
import com.pcwatch.backend.auth.PcWatchPrincipal;
import com.pcwatch.backend.common.exception.ResourceNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

@Service
public class HybridStatusService {

    private static final Logger log = LoggerFactory.getLogger(HybridStatusService.class);

    private final StatusRepository statusRepository;
    private final DepartmentAccessGuard departmentAccessGuard;
    private final Clock clock;

    public HybridStatusService(StatusRepository statusRepository,
                               DepartmentAccessGuard departmentAccessGuard,
                               Clock clock) {
        this.statusRepository = statusRepository;
        this.departmentAccessGuard = departmentAccessGuard;
        this.clock = clock;
    }

    @Transactional
    public void applyHeartbeatPowerObservation(UUID pcId,
                                               Instant serverNow,
                                               List<AgentDtos.PowerEventPayload> powerEvents) {
        if (pcId == null) {
            return;
        }
        StatusEnums.PowerState nextPower = StatusEnums.PowerState.ACTIVE;
        Instant eventAt = null;
        Instant sleepStartedAt = null;
        boolean clearSleep = true;

        if (powerEvents != null && !powerEvents.isEmpty()) {
            for (AgentDtos.PowerEventPayload ev : powerEvents) {
                String type = ev.eventType() == null ? "" : ev.eventType().trim().toUpperCase();
                if (type.contains("SHUTDOWN") || type.contains("POWER_OFF")) {
                    nextPower = StatusEnums.PowerState.SHUTDOWN_CONFIRMED;
                    eventAt = serverNow;
                    clearSleep = true;
                } else if (type.contains("HIBERNATE")) {
                    nextPower = StatusEnums.PowerState.HIBERNATING;
                    eventAt = serverNow;
                    sleepStartedAt = serverNow;
                    clearSleep = false;
                } else if (type.contains("SLEEP") || type.contains("SUSPEND")) {
                    nextPower = StatusEnums.PowerState.SLEEPING;
                    eventAt = serverNow;
                    sleepStartedAt = serverNow;
                    clearSleep = false;
                } else if (type.contains("WAKE") || type.contains("RESUME") || type.contains("BOOT")) {
                    nextPower = StatusEnums.PowerState.ACTIVE;
                    eventAt = serverNow;
                    clearSleep = true;
                }
            }
        }
        statusRepository.updatePowerObservation(pcId, nextPower, eventAt, sleepStartedAt, clearSleep, serverNow);
    }

    @Transactional
    public void recalculateForPc(UUID pcId) {
        if (pcId == null) {
            return;
        }
        statusRepository.findForUpdateWithAgent(pcId).ifPresent(row -> {
            Instant now = Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
            HybridStatusClassifier.Output out = HybridStatusClassifier.calculate(
                    new HybridStatusClassifier.Input(
                            row.agentStatus(),
                            row.enrollmentStatus(),
                            row.heartbeatIntervalSec() == null ? 60 : row.heartbeatIntervalSec(),
                            row.enrolledAt(),
                            row.lastHeartbeatAt(),
                            row.networkStatus(),
                            row.lastPingAttemptAt(),
                            row.powerState(),
                            row.sleepStartedAt(),
                            now
                    ));

            Instant sleepExpiredAt = (out.sleepExpired() && row.sleepExpiredAt() == null) ? now : null;
            boolean changed = out.overallStatus() != row.overallStatus()
                    || out.effectiveAgentStatus() != row.agentStatus()
                    || sleepExpiredAt != null
                    || row.statusCalculatedAt() == null;

            if (changed) {
                statusRepository.updateCalculatedStatus(
                        pcId, out.overallStatus(), out.effectiveAgentStatus(), sleepExpiredAt, now);
            }
        });
    }

    public void recalculateForPcs(List<UUID> pcIds) {
        if (pcIds == null || pcIds.isEmpty()) {
            return;
        }
        for (UUID pcId : pcIds) {
            try {
                recalculateForPc(pcId);
            } catch (Exception ex) {
                log.warn("Failed to recalculate hybrid status for pcId={}", pcId, ex);
            }
        }
    }

    public int reconcileStaleAndSleepingStates() {
        Instant now = Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
        Instant staleCutoff = now.minusSeconds(150L);
        Instant sleepExpiryCutoff = now.minus(HybridStatusClassifier.SLEEP_EXPIRY_HOURS, ChronoUnit.HOURS);

        List<UUID> candidates = statusRepository.findPcIdsNeedingReconciliation(staleCutoff, sleepExpiryCutoff);
        recalculateForPcs(candidates);
        return candidates.size();
    }

    @Transactional(readOnly = true)
    public StatusRepository.PcStatusRow getPcStatus(PcWatchPrincipal principal, UUID pcId) {
        StatusRepository.PcStatusRow row = statusRepository.findByPcId(pcId)
                .orElseThrow(() -> new ResourceNotFoundException("Status not found for PC: " + pcId));
        departmentAccessGuard.assertCanAccessDepartment(principal, row.departmentId());
        return row;
    }

    @Transactional(readOnly = true)
    public List<StatusRepository.PcStatusRow> listStatuses(PcWatchPrincipal principal,
                                                           UUID departmentId,
                                                           StatusEnums.OverallStatus overallFilter,
                                                           int limit,
                                                           int offset) {
        UUID effectiveDept = departmentId;
        if (principal.isDepartmentScopedOnly()) {
            departmentAccessGuard.assertCanAccessDepartment(principal, principal.departmentId());
            effectiveDept = principal.departmentId();
        }
        return statusRepository.listStatuses(effectiveDept, overallFilter, limit, offset);
    }

    @Transactional(readOnly = true)
    public StatusRepository.FleetStatusSummary getFleetStatusSummary(PcWatchPrincipal principal, UUID departmentId) {
        UUID effectiveDept = departmentId;
        if (principal.isDepartmentScopedOnly()) {
            departmentAccessGuard.assertCanAccessDepartment(principal, principal.departmentId());
            effectiveDept = principal.departmentId();
        }
        return statusRepository.getFleetStatusSummary(effectiveDept);
    }

    @Transactional(readOnly = true)
    public List<StatusRepository.SessionHistoryRow> getSessionHistory(PcWatchPrincipal principal, UUID pcId, int limit) {
        getPcStatus(principal, pcId);
        return statusRepository.listSessionsForPc(pcId, limit);
    }
}
