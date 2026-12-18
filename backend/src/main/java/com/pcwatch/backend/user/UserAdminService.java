package com.pcwatch.backend.user;

import com.pcwatch.backend.audit.AuditService;
import com.pcwatch.backend.auth.RoleName;
import com.pcwatch.backend.common.exception.ConflictException;
import com.pcwatch.backend.common.exception.ResourceNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class UserAdminService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuditService auditService;
    private final Clock clock;

    public UserAdminService(UserRepository userRepository,
                            PasswordEncoder passwordEncoder,
                            AuditService auditService,
                            Clock clock) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.auditService = auditService;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<UserRepository.UserSummary> listUsers() {
        return userRepository.listAllUsers();
    }

    @Transactional
    public UserRepository.UserSummary createUser(UUID actorId,
                                                 String actorUsername,
                                                 String username,
                                                 String email,
                                                 String initialPassword,
                                                 String fullName,
                                                 UUID departmentId,
                                                 Set<RoleName> roles,
                                                 String sourceIp) {
        if (userRepository.findByUsernameOrEmail(username).isPresent()
                || userRepository.findByUsernameOrEmail(email).isPresent()) {
            throw new ConflictException("Username or email already exists");
        }
        if (roles.contains(RoleName.DEPARTMENT_ADMIN) && departmentId == null) {
            throw new IllegalArgumentException("DEPARTMENT_ADMIN users must have a departmentId");
        }

        UUID userId = UUID.randomUUID();
        Instant now = Instant.now(clock);
        String hash = passwordEncoder.encode(initialPassword);
        userRepository.insertUser(userId, username, email, hash, fullName, departmentId, true, now);
        userRepository.replaceRoles(userId, roles);

        auditService.record(actorId, actorUsername, "USER_CREATED", "USER", userId.toString(),
                sourceIp, "SUCCESS", Map.of("username", username, "roles", roles.stream().map(Enum::name).toList()));

        return userRepository.findById(userId)
                .map(u -> new UserRepository.UserSummary(
                        u.userId(), u.username(), u.email(), u.fullName(), u.departmentId(),
                        u.active(), u.mustChangePassword(), u.mfaEnabled(), u.roles(), u.lastLoginAt(), now))
                .orElseThrow();
    }

    @Transactional
    public void updateUserStatusAndRoles(UUID actorId,
                                           String actorUsername,
                                           UUID targetUserId,
                                           Boolean active,
                                           Set<RoleName> roles,
                                           String sourceIp) {
        UserRecord existing = userRepository.findById(targetUserId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        Instant now = Instant.now(clock);
        if (active != null) {
            userRepository.setActive(targetUserId, active, now);
        }
        if (roles != null && !roles.isEmpty()) {
            userRepository.replaceRoles(targetUserId, roles);
        }
        auditService.record(actorId, actorUsername, "USER_UPDATED", "USER", targetUserId.toString(),
                sourceIp, "SUCCESS", Map.of("targetUsername", existing.username()));
    }
}
