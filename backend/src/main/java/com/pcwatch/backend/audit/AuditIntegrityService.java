package com.pcwatch.backend.audit;

import com.pcwatch.backend.auth.PcWatchPrincipal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class AuditIntegrityService {

    public enum IntegrityState {
        VALID,
        INVALID,
        INCOMPLETE,
        VERIFICATION_ERROR
    }

    public record StreamIntegrityReport(
            String stream,
            IntegrityState state,
            Instant verifiedAt,
            int recordsVerified,
            long expectedHeadSeq,
            Long failedAtSeq,
            String expectedHash,
            String observedHash,
            String message
    ) {
    }

    private final AuditService auditService;
    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;

    public AuditIntegrityService(AuditService auditService, JdbcTemplate jdbcTemplate, Clock clock) {
        this.auditService = auditService;
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
    }

    @Transactional
    public List<StreamIntegrityReport> verifyStreams(PcWatchPrincipal principal, String streamParam, String sourceIp) {
        Instant now = Instant.now(clock);
        List<String> targets = (streamParam == null || streamParam.isBlank() || "ALL".equalsIgnoreCase(streamParam))
                ? List.of(AuditService.APP_CHAIN, AuditService.COMMAND_CHAIN)
                : List.of(streamParam.trim().toUpperCase());

        List<StreamIntegrityReport> reports = targets.stream()
                .map(s -> verifySingleStream(s, now))
                .toList();

        for (StreamIntegrityReport r : reports) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("stream", r.stream());
            details.put("state", r.state().name());
            details.put("recordsVerified", r.recordsVerified());
            details.put("expectedHeadSeq", r.expectedHeadSeq());
            details.put("failedAtSeq", r.failedAtSeq());
            auditService.record(
                    principal != null ? principal.userId() : null,
                    principal != null ? principal.username() : "system",
                    "AUDIT_CHAIN_VERIFIED",
                    "AUDIT_CHAIN",
                    r.stream(),
                    sourceIp,
                    r.state() == IntegrityState.VALID ? "SUCCESS" : "FAILURE",
                    details);
        }

        return reports;
    }

    private StreamIntegrityReport verifySingleStream(String chainName, Instant verifiedAt) {
        try {
            Map<String, Object> head = jdbcTemplate.queryForMap(
                    "SELECT last_seq, last_hash FROM audit_chain_head WHERE chain_name = ?",
                    chainName);
            long headSeq = ((Number) head.get("last_seq")).longValue();
            String headHash = (String) head.get("last_hash");

            AuditService.ChainVerificationResult res = AuditService.COMMAND_CHAIN.equals(chainName)
                    ? auditService.verifyCommandChain()
                    : auditService.verifyChain();

            if (!res.valid()) {
                return new StreamIntegrityReport(
                        chainName,
                        IntegrityState.INVALID,
                        verifiedAt,
                        res.totalRecords(),
                        headSeq,
                        res.failedAtSeq(),
                        null,
                        null,
                        res.message());
            }

            if (res.totalRecords() != headSeq) {
                return new StreamIntegrityReport(
                        chainName,
                        IntegrityState.INCOMPLETE,
                        verifiedAt,
                        res.totalRecords(),
                        headSeq,
                        null,
                        headHash,
                        null,
                        "Chain head sequence (" + headSeq + ") does not match stored record count (" + res.totalRecords() + ")");
            }

            return new StreamIntegrityReport(
                    chainName,
                    IntegrityState.VALID,
                    verifiedAt,
                    res.totalRecords(),
                    headSeq,
                    null,
                    headHash,
                    headHash,
                    "All " + res.totalRecords() + " record(s) verified against RFC 8785 JCS + SHA-256 chain");
        } catch (Exception ex) {
            return new StreamIntegrityReport(
                    chainName,
                    IntegrityState.VERIFICATION_ERROR,
                    verifiedAt,
                    0,
                    0L,
                    null,
                    null,
                    null,
                    "Verification error: " + ex.getMessage());
        }
    }
}
