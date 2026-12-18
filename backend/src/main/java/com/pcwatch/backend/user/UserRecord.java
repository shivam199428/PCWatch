package com.pcwatch.backend.user;

import com.pcwatch.backend.auth.RoleName;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

public record UserRecord(
        UUID userId,
        String username,
        String email,
        String passwordHash,
        String fullName,
        UUID departmentId,
        boolean active,
        boolean mustChangePassword,
        boolean mfaEnabled,
        String totpSecretEncrypted,
        int failedLoginAttempts,
        Instant lockedUntil,
        Instant lastLoginAt,
        Set<RoleName> roles) {
}
