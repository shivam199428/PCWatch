package com.pcwatch.backend.agent;

import com.pcwatch.backend.audit.AuditService;
import com.pcwatch.backend.command.CommandDtos;
import com.pcwatch.backend.command.CommandService;
import com.pcwatch.backend.common.exception.ConflictException;
import com.pcwatch.backend.common.exception.ResourceNotFoundException;
import com.pcwatch.backend.status.HybridStatusService;
import com.pcwatch.backend.status.SessionHistoryService;
import org.erdtman.jcs.JsonCanonicalizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class AgentHeartbeatService {

    private static final Logger log = LoggerFactory.getLogger(AgentHeartbeatService.class);
    private static final DateTimeFormatter UTC_MICRO_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'").withZone(ZoneOffset.UTC);

    private final AgentRepository agentRepository;
    private final AuditService auditService;
    private final HybridStatusService hybridStatusService;
    private final SessionHistoryService sessionHistoryService;
    private final CommandService commandService;
    private final Clock clock;
    private final ObjectMapper objectMapper;

    public AgentHeartbeatService(AgentRepository agentRepository,
                                 AuditService auditService,
                                 HybridStatusService hybridStatusService,
                                 SessionHistoryService sessionHistoryService,
                                 CommandService commandService,
                                 Clock clock) {
        this.agentRepository = agentRepository;
        this.auditService = auditService;
        this.hybridStatusService = hybridStatusService;
        this.sessionHistoryService = sessionHistoryService;
        this.commandService = commandService;
        this.clock = clock;
        this.objectMapper = JsonMapper.builder().build();
    }

    @Transactional
    public AgentDtos.HeartbeatResponse processHeartbeat(AgentPrincipal principal,
                                                        AgentDtos.HeartbeatRequest request,
                                                        String sourceIp) {
        Instant serverNow = Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
        AgentRepository.AgentAuthRow agent = agentRepository.findAgentConfigById(principal.agentId())
                .orElseThrow(() -> new ResourceNotFoundException("Agent not found"));

        String minSupportedVersion = agentRepository.getSystemConfig("agent.min_supported_version", "0.5.0");
        if (!AgentVersionUtil.isAtLeast(request.agentVersion(), minSupportedVersion)) {
            auditService.record(null, "agent:" + principal.agentId(), "AGENT_HEARTBEAT_REJECTED",
                    "AGENT", principal.agentId().toString(), sourceIp, "FAILURE",
                    Map.of("reason", "VERSION_BELOW_MINIMUM", "agentVersion", request.agentVersion(),
                            "minSupportedVersion", minSupportedVersion));
            throw new IllegalArgumentException(
                    "Agent version " + request.agentVersion() + " is below minimum supported version " + minSupportedVersion);
        }

        String requestHash = computeCanonicalHeartbeatHash(request);
        boolean insertedNew = agentRepository.tryInsertHeartbeatDedup(
                principal.agentId(), request.heartbeatIdempotencyKey(), requestHash, serverNow);

        long clockSkewSec = Duration.between(serverNow, request.agentTimestamp()).getSeconds();
        long maxClockSkewSec = parseLongConfig(
                agentRepository.getSystemConfig("agent.max_clock_skew_sec", "300"), 300L);
        boolean clockSkewWarning = Math.abs(clockSkewSec) > maxClockSkewSec;

        if (!insertedNew) {
            String storedHash = agentRepository.findHeartbeatDedupHash(
                            principal.agentId(), request.heartbeatIdempotencyKey())
                    .orElseThrow(() -> new ConflictException("Concurrent heartbeat deduplication conflict"));
            if (!storedHash.equals(requestHash)) {
                auditService.record(null, "agent:" + principal.agentId(), "AGENT_HEARTBEAT_REJECTED",
                        "AGENT", principal.agentId().toString(), sourceIp, "FAILURE",
                        Map.of("reason", "IDEMPOTENCY_HASH_MISMATCH",
                                "idempotencyKey", request.heartbeatIdempotencyKey().toString()));
                throw new ConflictException("Heartbeat idempotency key reused with modified payload");
            }

            auditService.record(null, "agent:" + principal.agentId(), "AGENT_HEARTBEAT_REPLAYED",
                    "AGENT", principal.agentId().toString(), sourceIp, "SUCCESS",
                    Map.of("idempotencyKey", request.heartbeatIdempotencyKey().toString()));

            return buildResponse(serverNow, agent, clockSkewSec, clockSkewWarning);
        }

        if (clockSkewWarning) {
            log.warn("Agent {} reported suspicious clock skew of {}s (threshold={}s)",
                    principal.agentId(), clockSkewSec, maxClockSkewSec);
        }

        agentRepository.insertHeartbeat(
                agent.pcId(),
                agent.agentId(),
                request.heartbeatIdempotencyKey(),
                serverNow,
                request.agentTimestamp().truncatedTo(ChronoUnit.MICROS),
                request.bootTime() == null ? null : request.bootTime().truncatedTo(ChronoUnit.MICROS),
                request.uptimeSec(),
                request.cpuPercent(),
                request.ramPercent(),
                request.diskPercent(),
                request.ipAddress(),
                request.activeSessionsCount(),
                request.agentVersion());

        if (request.powerEvents() != null) {
            for (AgentDtos.PowerEventPayload ev : request.powerEvents()) {
                agentRepository.insertPowerEventIdempotent(agent.pcId(), agent.agentId(), ev, serverNow);
            }
        }

        agentRepository.updateAgentOnHeartbeat(
                agent.agentId(), serverNow, request.agentTimestamp().truncatedTo(ChronoUnit.MICROS),
                clockSkewSec, request.agentVersion(), request.ipAddress());

        if (agent.pcId() != null) {
            agentRepository.upsertPcStatusOnHeartbeat(
                    agent.pcId(), serverNow, request.bootTime(), request.uptimeSec(),
                    request.cpuPercent(), request.ramPercent(), request.diskPercent());
            hybridStatusService.applyHeartbeatPowerObservation(agent.pcId(), serverNow, request.powerEvents());
            sessionHistoryService.reconcileFromHeartbeat(
                    agent.pcId(),
                    agent.agentId(),
                    request.heartbeatIdempotencyKey(),
                    serverNow,
                    request.bootTime() == null ? null : request.bootTime().truncatedTo(ChronoUnit.MICROS),
                    request.activeSessionsCount(),
                    request.powerEvents());
            hybridStatusService.recalculateForPc(agent.pcId());
            commandService.reconcileOutcomeUnknownOnBoot(
                    agent.pcId(),
                    request.bootTime() == null ? null : request.bootTime().truncatedTo(ChronoUnit.MICROS),
                    serverNow);
        }

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("idempotencyKey", request.heartbeatIdempotencyKey().toString());
        details.put("pcId", agent.pcId() == null ? null : agent.pcId().toString());
        details.put("clockSkewSec", clockSkewSec);
        details.put("clockSkewWarning", clockSkewWarning);
        auditService.record(null, "agent:" + principal.agentId(), "AGENT_HEARTBEAT_ACCEPTED",
                "AGENT", principal.agentId().toString(), sourceIp, "SUCCESS", details);

        return buildResponse(serverNow, agent, clockSkewSec, clockSkewWarning);
    }

    private AgentDtos.HeartbeatResponse buildResponse(Instant serverNow,
                                                      AgentRepository.AgentAuthRow agent,
                                                      long clockSkewSec,
                                                      boolean clockSkewWarning) {
        List<Object> pendingCommands = "ACTIVE".equals(agent.enrollmentStatus())
                ? List.copyOf(commandService.deliverPendingCommandsForAgent(agent.agentId(), serverNow))
                : List.of();
        List<UUID> cancelledIds = "ACTIVE".equals(agent.enrollmentStatus())
                ? commandService.findRecentlyCancelledCommandIds(agent.agentId(), serverNow)
                : List.of();
        return new AgentDtos.HeartbeatResponse(
                serverNow,
                agent.enrollmentStatus(),
                clockSkewSec,
                clockSkewWarning,
                agentRepository.listTrustedCommandKeys(),
                new AgentDtos.AgentRuntimeConfigDto(
                        agent.heartbeatIntervalSec(),
                        agent.fastPollIntervalSec(),
                        agent.metricsEnabled()),
                pendingCommands,
                cancelledIds
        );
    }

    public String computeCanonicalHeartbeatHash(AgentDtos.HeartbeatRequest request) {
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("agentTimestamp", formatMicros(request.agentTimestamp()));
        canonical.put("agentVersion", request.agentVersion());
        canonical.put("ipAddress", request.ipAddress());
        canonical.put("bootTime", request.bootTime() == null ? null : formatMicros(request.bootTime()));
        canonical.put("uptimeSec", request.uptimeSec());
        canonical.put("cpuPercent", request.cpuPercent());
        canonical.put("ramPercent", request.ramPercent());
        canonical.put("diskPercent", request.diskPercent());
        canonical.put("activeSessionsCount", request.activeSessionsCount());
        List<Map<String, Object>> events = request.powerEvents() == null
                ? List.of()
                : request.powerEvents().stream().map(ev -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("eventType", ev.eventType());
                    m.put("confidence", ev.confidence());
                    m.put("eventId", ev.eventId());
                    m.put("occurredAtUtc", formatMicros(ev.occurredAtUtc()));
                    return m;
                }).toList();
        canonical.put("powerEvents", events);

        try {
            String rawJson = objectMapper.writeValueAsString(canonical);
            String jcsJson = new JsonCanonicalizer(rawJson).getEncodedString();
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(jcsJson.getBytes(StandardCharsets.UTF_8)));
        } catch (IOException | NoSuchAlgorithmException ex) {
            throw new IllegalStateException("Failed to canonicalize heartbeat payload", ex);
        }
    }

    private static String formatMicros(Instant instant) {
        return UTC_MICRO_FORMATTER.format(instant.truncatedTo(ChronoUnit.MICROS));
    }

    private static long parseLongConfig(String value, long fallback) {
        try {
            return Long.parseLong(value.trim());
        } catch (Exception ex) {
            return fallback;
        }
    }
}
