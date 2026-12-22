package com.pcwatch.backend.agent;

import com.pcwatch.backend.audit.AuditService;
import com.pcwatch.backend.auth.DepartmentAccessGuard;
import com.pcwatch.backend.auth.PcWatchPrincipal;
import com.pcwatch.backend.common.exception.ConflictException;
import com.pcwatch.backend.common.exception.ResourceNotFoundException;
import com.pcwatch.backend.config.PcWatchProperties;
import com.pcwatch.backend.status.HybridStatusService;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class AgentEnrollmentService {

    private static final int AGENT_TOKEN_TTL_DAYS = 90;
    private static final Set<String> VALID_OS_FAMILIES = Set.of("WINDOWS", "LINUX", "UNKNOWN");

    private final AgentRepository agentRepository;
    private final AuditService auditService;
    private final DepartmentAccessGuard departmentAccessGuard;
    private final HybridStatusService hybridStatusService;
    private final PcWatchProperties properties;
    private final Clock clock;

    public AgentEnrollmentService(AgentRepository agentRepository,
                                  AuditService auditService,
                                  DepartmentAccessGuard departmentAccessGuard,
                                  HybridStatusService hybridStatusService,
                                  PcWatchProperties properties,
                                  Clock clock) {
        this.agentRepository = agentRepository;
        this.auditService = auditService;
        this.departmentAccessGuard = departmentAccessGuard;
        this.hybridStatusService = hybridStatusService;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional
    public AgentDtos.CreateEnrollmentResponse createEnrollment(PcWatchPrincipal actor,
                                                               AgentDtos.CreateEnrollmentRequest request,
                                                               String sourceIp) {
        if (request.targetPcId() != null && !agentRepository.activePcExists(request.targetPcId())) {
            throw new ResourceNotFoundException("Active PC not found: " + request.targetPcId());
        }
        UUID enrollmentId = UUID.randomUUID();
        String rawToken = AgentTokenUtil.generateEnrollmentToken();
        String tokenHash = AgentTokenUtil.sha256Hex(rawToken);
        int maxUses = request.maxUses() == null ? 1 : request.maxUses();
        int expiresInHours = request.expiresInHours() == null ? 24 : request.expiresInHours();
        Instant expiresAt = Instant.now(clock).plus(expiresInHours, ChronoUnit.HOURS);

        agentRepository.insertEnrollment(
                enrollmentId, tokenHash, request.targetPcId(), request.label(), maxUses, expiresAt, actor.userId());

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("enrollmentId", enrollmentId.toString());
        details.put("targetPcId", request.targetPcId() == null ? null : request.targetPcId().toString());
        details.put("maxUses", maxUses);
        details.put("expiresAt", expiresAt.toString());
        auditService.record(actor.userId(), actor.username(), "AGENT_ENROLLMENT_REQUESTED",
                "AGENT_ENROLLMENT", enrollmentId.toString(), sourceIp, "SUCCESS", details);

        return new AgentDtos.CreateEnrollmentResponse(
                enrollmentId, rawToken, request.targetPcId(), request.label(), maxUses, expiresAt);
    }

    @Transactional
    public AgentDtos.AgentEnrollResponse enroll(String rawEnrollmentToken,
                                                AgentDtos.AgentEnrollRequest request,
                                                String sourceIp) {
        if (rawEnrollmentToken == null || !rawEnrollmentToken.startsWith(AgentTokenUtil.ENROLLMENT_PREFIX)) {
            throw new BadCredentialsException("Valid enrollment token is required");
        }
        String tokenHash = AgentTokenUtil.sha256Hex(rawEnrollmentToken);
        AgentRepository.EnrollmentRow enrollment = agentRepository.findEnrollmentForUpdateByHash(tokenHash)
                .orElseThrow(() -> new BadCredentialsException("Invalid enrollment token"));

        Instant now = Instant.now(clock);
        if (enrollment.isRevoked()) {
            throw new BadCredentialsException("Enrollment token has been revoked");
        }
        if (!enrollment.expiresAt().isAfter(now)) {
            throw new BadCredentialsException("Enrollment token has expired");
        }
        if (enrollment.usedCount() >= enrollment.maxUses()) {
            throw new BadCredentialsException("Enrollment token usage limit exceeded");
        }

        String minSupportedVersion = agentRepository.getSystemConfig("agent.min_supported_version", "0.5.0");
        if (!AgentVersionUtil.isAtLeast(request.agentVersion(), minSupportedVersion)) {
            throw new IllegalArgumentException(
                    "Agent version " + request.agentVersion() + " is below minimum supported version " + minSupportedVersion);
        }

        Optional<String> existingStatus = agentRepository.findAgentStatusByInstallationId(request.installationId());
        if (existingStatus.isPresent()) {
            String status = existingStatus.get();
            auditService.record(null, "enrollment:" + enrollment.enrollmentId(), "AGENT_IDENTITY_CONFLICT",
                    "AGENT", request.installationId().toString(), sourceIp, "FAILURE",
                    Map.of("existingStatus", status, "installationId", request.installationId().toString()));
            if ("REVOKED".equals(status)) {
                throw new BadCredentialsException("Installation identity has been revoked");
            }
            throw new ConflictException("Agent installationId is already registered with status: " + status);
        }

        String osFamily = normalizeOsFamily(request.osFamily());
        UUID targetPcId = enrollment.targetPcId();
        String enrollmentStatus;
        if (targetPcId != null) {
            if (!agentRepository.activePcExists(targetPcId)) {
                throw new ResourceNotFoundException("Target PC is not active: " + targetPcId);
            }
            agentRepository.markPriorActiveAgentsReplaced(targetPcId);
            enrollmentStatus = "ACTIVE";
        } else {
            // Approved Phase 1/7 rule: never silently create or match a PC by hostname/MAC/IP/serial.
            enrollmentStatus = "PENDING_LINK";
        }

        agentRepository.incrementEnrollmentUsage(enrollment.enrollmentId());

        UUID agentId = UUID.randomUUID();
        String rawAgentToken = AgentTokenUtil.generateAgentToken();
        String agentTokenHash = AgentTokenUtil.sha256Hex(rawAgentToken);
        Instant tokenExpiresAt = now.plus(AGENT_TOKEN_TTL_DAYS, ChronoUnit.DAYS);
        int heartbeatInterval = properties.getMonitoring().getHeartbeatIntervalSec();
        int fastPollInterval = 15;
        boolean metricsEnabled = true;

        agentRepository.insertAgent(
                agentId, targetPcId, enrollment.enrollmentId(), request.installationId(), agentTokenHash,
                osFamily, request.hostname(), request.ipAddress(), request.macAddress(), request.serialNumber(),
                request.osName(), request.osVersion(), request.agentVersion(), request.serviceAccount(),
                heartbeatInterval, fastPollInterval, metricsEnabled, enrollmentStatus, tokenExpiresAt, now);

        if (targetPcId != null) {
            agentRepository.upsertPcStatusAgentState(targetPcId, "HEALTHY", now);
            hybridStatusService.recalculateForPc(targetPcId);
        }

        String auditAction = "ACTIVE".equals(enrollmentStatus) ? "AGENT_ENROLLED" : "AGENT_PENDING_LINK";
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("agentId", agentId.toString());
        details.put("installationId", request.installationId().toString());
        details.put("pcId", targetPcId == null ? null : targetPcId.toString());
        details.put("osFamily", osFamily);
        details.put("agentVersion", request.agentVersion());
        auditService.record(null, "agent:" + agentId, auditAction,
                "AGENT", agentId.toString(), sourceIp, "SUCCESS", details);

        return new AgentDtos.AgentEnrollResponse(
                targetPcId,
                agentId,
                rawAgentToken,
                enrollmentStatus,
                minSupportedVersion,
                agentRepository.listTrustedCommandKeys(),
                new AgentDtos.AgentRuntimeConfigDto(heartbeatInterval, fastPollInterval, metricsEnabled)
        );
    }

    @Transactional(readOnly = true)
    public AgentDtos.AgentEnrollmentStatusResponse getEnrollmentStatus(AgentPrincipal principal) {
        AgentRepository.AgentAuthRow agent = agentRepository.findAgentConfigById(principal.agentId())
                .orElseThrow(() -> new ResourceNotFoundException("Agent not found"));
        String minSupportedVersion = agentRepository.getSystemConfig("agent.min_supported_version", "0.5.0");
        return new AgentDtos.AgentEnrollmentStatusResponse(
                agent.agentId(),
                agent.pcId(),
                agent.enrollmentStatus(),
                minSupportedVersion,
                new AgentDtos.AgentRuntimeConfigDto(
                        agent.heartbeatIntervalSec(), agent.fastPollIntervalSec(), agent.metricsEnabled())
        );
    }

    @Transactional
    public AgentDtos.AgentSummaryDto linkAgent(PcWatchPrincipal actor,
                                               UUID agentId,
                                               AgentDtos.LinkAgentRequest request,
                                               String sourceIp) {
        AgentDtos.AgentSummaryDto agent = agentRepository.findAgentForUpdate(agentId)
                .orElseThrow(() -> new ResourceNotFoundException("Agent not found: " + agentId));
        if (!"PENDING_LINK".equals(agent.enrollmentStatus())) {
            throw new ConflictException("Agent is not in PENDING_LINK state (current: " + agent.enrollmentStatus() + ")");
        }

        Instant now = Instant.now(clock);
        UUID targetPcId;
        if (request.createNewPc()) {
            targetPcId = UUID.randomUUID();
            agentRepository.createPcFromAgent(targetPcId, agent, request.departmentId(), request.locationId(), actor.userId());
        } else {
            if (request.pcId() == null) {
                throw new IllegalArgumentException("pcId is required unless createNewPc=true");
            }
            if (!agentRepository.activePcExists(request.pcId())) {
                throw new ResourceNotFoundException("Active PC not found: " + request.pcId());
            }
            targetPcId = request.pcId();
        }

        agentRepository.markPriorActiveAgentsReplaced(targetPcId);
        agentRepository.linkAgentToPc(agentId, targetPcId, now);
        int backfilledHeartbeats = agentRepository.backfillHeartbeatsForAgent(agentId, targetPcId);
        int backfilledPowerEvents = agentRepository.backfillPowerEventsForAgent(agentId, targetPcId);
        agentRepository.upsertPcStatusAgentState(targetPcId, "HEALTHY", now);
        hybridStatusService.recalculateForPc(targetPcId);

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("pcId", targetPcId.toString());
        details.put("createNewPc", request.createNewPc());
        details.put("backfilledHeartbeats", backfilledHeartbeats);
        details.put("backfilledPowerEvents", backfilledPowerEvents);
        auditService.record(actor.userId(), actor.username(), "AGENT_LINKED",
                "AGENT", agentId.toString(), sourceIp, "SUCCESS", details);

        return agentRepository.findAgentById(agentId)
                .orElseThrow(() -> new ResourceNotFoundException("Agent not found after link"));
    }

    @Transactional
    public AgentDtos.RotateTokenResponse rotateAgentTokenByAdmin(PcWatchPrincipal actor,
                                                                   UUID agentId,
                                                                   String sourceIp) {
        AgentDtos.AgentSummaryDto agent = agentRepository.findAgentForUpdate(agentId)
                .orElseThrow(() -> new ResourceNotFoundException("Agent not found: " + agentId));
        if ("REVOKED".equals(agent.enrollmentStatus()) || "REPLACED".equals(agent.enrollmentStatus())) {
            throw new ConflictException("Cannot rotate token for agent in status: " + agent.enrollmentStatus());
        }
        return doRotateToken(agentId, actor.userId(), actor.username(), sourceIp);
    }

    @Transactional
    public AgentDtos.RotateTokenResponse rotateAgentTokenBySelf(AgentPrincipal principal, String sourceIp) {
        AgentDtos.AgentSummaryDto agent = agentRepository.findAgentForUpdate(principal.agentId())
                .orElseThrow(() -> new ResourceNotFoundException("Agent not found: " + principal.agentId()));
        if ("REVOKED".equals(agent.enrollmentStatus()) || "REPLACED".equals(agent.enrollmentStatus())) {
            throw new BadCredentialsException("Agent credentials are no longer valid");
        }
        return doRotateToken(principal.agentId(), null, "agent:" + principal.agentId(), sourceIp);
    }

    private AgentDtos.RotateTokenResponse doRotateToken(UUID agentId,
                                                        UUID actorUserId,
                                                        String actorUsername,
                                                        String sourceIp) {
        Instant now = Instant.now(clock);
        Instant newExpiresAt = now.plus(AGENT_TOKEN_TTL_DAYS, ChronoUnit.DAYS);
        String newRawToken = AgentTokenUtil.generateAgentToken();
        String newHash = AgentTokenUtil.sha256Hex(newRawToken);
        agentRepository.rotateAgentToken(agentId, newHash, newExpiresAt, now);

        auditService.record(actorUserId, actorUsername, "AGENT_CREDENTIAL_ROTATED",
                "AGENT", agentId.toString(), sourceIp, "SUCCESS",
                Map.of("tokenExpiresAt", newExpiresAt.toString()));

        return new AgentDtos.RotateTokenResponse(agentId, newRawToken, newExpiresAt);
    }

    @Transactional
    public AgentDtos.AgentSummaryDto revokeAgent(PcWatchPrincipal actor,
                                                 UUID agentId,
                                                 String reason,
                                                 String sourceIp) {
        AgentDtos.AgentSummaryDto agent = agentRepository.findAgentForUpdate(agentId)
                .orElseThrow(() -> new ResourceNotFoundException("Agent not found: " + agentId));
        if ("REVOKED".equals(agent.enrollmentStatus())) {
            return agent;
        }
        Instant now = Instant.now(clock);
        agentRepository.revokeAgent(agentId, now, reason);
        if (agent.pcId() != null) {
            agentRepository.upsertPcStatusAgentState(agent.pcId(), "REVOKED", now);
            hybridStatusService.recalculateForPc(agent.pcId());
        }

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("pcId", agent.pcId() == null ? null : agent.pcId().toString());
        details.put("reason", reason);
        auditService.record(actor.userId(), actor.username(), "AGENT_REVOKED",
                "AGENT", agentId.toString(), sourceIp, "SUCCESS", details);

        return agentRepository.findAgentById(agentId)
                .orElseThrow(() -> new ResourceNotFoundException("Agent not found after revoke"));
    }

    @Transactional(readOnly = true)
    public List<AgentDtos.AgentSummaryDto> listAgents(PcWatchPrincipal actor,
                                                      String status,
                                                      String osFamily,
                                                      UUID departmentId,
                                                      int limit,
                                                      int offset) {
        UUID effectiveDept = departmentId;
        if (actor.isDepartmentScopedOnly()) {
            departmentAccessGuard.assertCanAccessDepartment(actor, actor.departmentId());
            effectiveDept = actor.departmentId();
        }
        return agentRepository.listAgents(status, osFamily, effectiveDept, limit, offset);
    }

    @Transactional(readOnly = true)
    public List<AgentDtos.AgentSummaryDto> listPendingLinks() {
        return agentRepository.listAgents("PENDING_LINK", null, null, 200, 0);
    }

    @Transactional(readOnly = true)
    public AgentDtos.AgentSummaryDto getAgent(PcWatchPrincipal actor, UUID agentId) {
        AgentDtos.AgentSummaryDto agent = agentRepository.findAgentById(agentId)
                .orElseThrow(() -> new ResourceNotFoundException("Agent not found: " + agentId));
        if (actor.isDepartmentScopedOnly()) {
            departmentAccessGuard.assertCanAccessDepartment(actor, agent.departmentId());
        }
        return agent;
    }

    @Transactional(readOnly = true)
    public List<AgentDtos.HeartbeatHistoryDto> getAgentHeartbeats(PcWatchPrincipal actor, UUID agentId, int limit) {
        getAgent(actor, agentId);
        return agentRepository.listHeartbeatsForAgent(agentId, limit);
    }

    private static String normalizeOsFamily(String raw) {
        String upper = raw == null ? "UNKNOWN" : raw.trim().toUpperCase();
        if (!VALID_OS_FAMILIES.contains(upper)) {
            throw new IllegalArgumentException("Unsupported osFamily: " + raw);
        }
        return upper;
    }
}
