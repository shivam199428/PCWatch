package com.pcwatch.backend.command;

import com.pcwatch.backend.agent.AgentPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/agent/commands")
@PreAuthorize("hasRole('AGENT')")
@Tag(name = "Agent Commands", description = "Agent command fast-poll, acknowledgement, execution authorization, and result reporting")
public class AgentCommandController {

    private final CommandService commandService;
    private final Clock clock;

    public AgentCommandController(CommandService commandService, Clock clock) {
        this.commandService = commandService;
        this.clock = clock;
    }

    @GetMapping("/pending")
    @Operation(summary = "Fast-poll pending and recently cancelled commands for the authenticated agent")
    public Map<String, Object> pollPending(@AuthenticationPrincipal AgentPrincipal principal) {
        Instant now = Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
        List<CommandDtos.PendingCommandPayload> pending = commandService.deliverPendingCommandsForAgent(principal.agentId(), now);
        List<UUID> cancelled = commandService.findRecentlyCancelledCommandIds(principal.agentId(), now);
        return Map.of(
                "serverTime", now,
                "pendingCommands", pending,
                "cancelledCommandIds", cancelled
        );
    }

    @PostMapping("/{commandId}/ack")
    @Operation(summary = "Acknowledge receipt of a signed remote power command")
    public CommandDtos.AckCommandResponse acknowledge(@AuthenticationPrincipal AgentPrincipal principal,
                                                      @PathVariable UUID commandId) {
        return commandService.acknowledgeCommand(principal.agentId(), commandId);
    }

    @PostMapping("/{commandId}/authorize-execution")
    @Operation(summary = "Request fresh single-use execution authorization for a scheduled command")
    public CommandDtos.AuthorizeExecutionResponse authorizeExecution(@AuthenticationPrincipal AgentPrincipal principal,
                                                                     @PathVariable UUID commandId) {
        return commandService.authorizeScheduledExecution(principal.agentId(), commandId);
    }

    @PostMapping("/{commandId}/result")
    @Operation(summary = "Commit atomic execution gate (EXECUTING) or report terminal command outcome")
    public CommandDtos.CommandResultResponse reportResult(@AuthenticationPrincipal AgentPrincipal principal,
                                                          @PathVariable UUID commandId,
                                                          @Valid @RequestBody CommandDtos.CommandResultRequest request) {
        return commandService.reportCommandResult(principal.agentId(), commandId, request);
    }
}
