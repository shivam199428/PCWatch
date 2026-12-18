package com.pcwatch.backend;

import com.pcwatch.backend.common.exception.ConflictException;
import com.pcwatch.backend.common.exception.GlobalExceptionHandler;
import com.pcwatch.backend.common.exception.ResourceNotFoundException;
import com.pcwatch.backend.config.PcWatchProperties;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class FoundationUnitTest {

    @Test
    void defaultPropertiesMatchApprovedBaseline() {
        PcWatchProperties props = new PcWatchProperties();
        assertThat(props.getEnvironment()).isEqualTo("dev");
        assertThat(props.getMonitoring().getHeartbeatIntervalSec()).isEqualTo(60);
        assertThat(props.getMonitoring().getPingIntervalSec()).isEqualTo(120);
        assertThat(props.getMonitoring().getPingMaxConcurrency()).isEqualTo(100);
        assertThat(props.getRetention().getRawTelemetryDays()).isEqualTo(30);
        assertThat(props.getRetention().getHeartbeatDedupHours()).isEqualTo(48);
    }

    @Test
    void exceptionHandlerProducesRfc9457ProblemDetail() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-18T12:00:00Z"), ZoneOffset.UTC);
        GlobalExceptionHandler handler = new GlobalExceptionHandler(fixedClock);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/system/test");

        ProblemDetail notFound = handler.handleNotFound(new ResourceNotFoundException("PC not found"), request);
        assertThat(notFound.getStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        assertThat(notFound.getTitle()).isEqualTo("Resource Not Found");
        assertThat(notFound.getDetail()).isEqualTo("PC not found");
        assertThat(notFound.getProperties()).containsEntry("timestamp", "2026-12-18T12:00:00Z");

        ProblemDetail conflict = handler.handleConflict(new ConflictException("Hash mismatch"), request);
        assertThat(conflict.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(conflict.getTitle()).isEqualTo("Conflict");
        assertThat(conflict.getDetail()).isEqualTo("Hash mismatch");
    }
}
