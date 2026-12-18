package com.pcwatch.backend.common.api;

import com.pcwatch.backend.config.PcWatchProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/system")
public class SystemStatusController {

    private final JdbcTemplate jdbcTemplate;
    private final PcWatchProperties properties;
    private final Clock clock;

    public SystemStatusController(JdbcTemplate jdbcTemplate, PcWatchProperties properties, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.properties = properties;
        this.clock = clock;
    }

    @GetMapping("/info")
    public Map<String, Object> getSystemInfo() {
        Integer configCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM system_config", Integer.class);
        return Map.of(
                "application", "pcwatch-backend",
                "environment", properties.getEnvironment(),
                "serverTimeUtc", Instant.now(clock).toString(),
                "configEntriesCount", configCount != null ? configCount : 0
        );
    }
}
