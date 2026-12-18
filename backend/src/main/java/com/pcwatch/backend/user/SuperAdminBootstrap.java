package com.pcwatch.backend.user;

import com.pcwatch.backend.audit.AuditService;
import com.pcwatch.backend.auth.RoleName;
import com.pcwatch.backend.config.PcWatchProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Component
public class SuperAdminBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SuperAdminBootstrap.class);
    private static final String DEFAULT_DEV_PASSWORD = "Admin@123";

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuditService auditService;
    private final PcWatchProperties properties;
    private final Clock clock;

    public SuperAdminBootstrap(UserRepository userRepository,
                               PasswordEncoder passwordEncoder,
                               AuditService auditService,
                               PcWatchProperties properties,
                               Clock clock) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.auditService = auditService;
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (userRepository.existsAnySuperAdmin() || userRepository.findByUsernameOrEmail("admin").isPresent()) {
            return;
        }

        String env = properties.getEnvironment();
        String configuredProdPass = properties.getSecurity().getBootstrapAdminPassword();
        String initialPassword;

        if ("prod".equalsIgnoreCase(env)) {
            if (configuredProdPass == null || configuredProdPass.isBlank()) {
                log.warn("No SUPER_ADMIN exists in production and PCWATCH_BOOTSTRAP_ADMIN_PASSWORD is not set; skipping automatic admin creation.");
                return;
            }
            initialPassword = configuredProdPass;
        } else {
            initialPassword = (configuredProdPass != null && !configuredProdPass.isBlank())
                    ? configuredProdPass
                    : DEFAULT_DEV_PASSWORD;
        }

        UUID adminId = UUID.randomUUID();
        Instant now = Instant.now(clock);
        String hash = passwordEncoder.encode(initialPassword);
        userRepository.insertUser(
                adminId,
                "admin",
                "admin@pcwatch.internal",
                hash,
                "Initial System Administrator",
                null,
                true,
                now);
        userRepository.replaceRoles(adminId, Set.of(RoleName.SUPER_ADMIN));

        auditService.record(
                adminId,
                "admin",
                "BOOTSTRAP_ADMIN_CREATED",
                "USER",
                adminId.toString(),
                "127.0.0.1",
                "SUCCESS",
                Map.of("environment", env, "mustChangePassword", true));

        log.info("Bootstrapped initial SUPER_ADMIN account 'admin' (mustChangePassword=true) for environment '{}'", env);
    }
}
