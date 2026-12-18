package com.pcwatch.backend.auth;

import com.pcwatch.backend.config.PcWatchProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    public static final String REFRESH_COOKIE_NAME = "pcwatch_refresh";

    private final AuthService authService;
    private final PcWatchProperties properties;

    public AuthController(AuthService authService, PcWatchProperties properties) {
        this.authService = authService;
        this.properties = properties;
    }

    @PostMapping("/login")
    public ResponseEntity<AuthTokenResponse> login(@Valid @RequestBody LoginRequest request,
                                                   HttpServletRequest httpRequest) {
        AuthService.LoginResult result = authService.login(
                request.username(), request.password(), request.totpCode(), resolveClientIp(httpRequest));
        ResponseCookie cookie = buildRefreshCookie(result.refreshToken(),
                Duration.ofDays(properties.getSecurity().getJwt().getRefreshTokenTtlDays()));
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(AuthTokenResponse.from(result.accessToken(), result.expiresInSeconds(), result.principal()));
    }

    @PostMapping("/refresh")
    public ResponseEntity<AuthTokenResponse> refresh(
            @CookieValue(name = REFRESH_COOKIE_NAME, required = false) String refreshToken,
            @RequestHeader(name = "X-Requested-With", required = false) String xRequestedWith,
            HttpServletRequest httpRequest) {
        if (!"XMLHttpRequest".equals(xRequestedWith)) {
            throw new AccessDeniedException("Missing anti-CSRF header");
        }
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new RefreshTokenService.InvalidRefreshTokenException("Missing refresh token cookie");
        }
        AuthService.RefreshResult result = authService.refresh(refreshToken, resolveClientIp(httpRequest));
        ResponseCookie cookie = buildRefreshCookie(result.refreshToken(),
                Duration.ofDays(properties.getSecurity().getJwt().getRefreshTokenTtlDays()));
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(AuthTokenResponse.from(result.accessToken(), result.expiresInSeconds(), result.principal()));
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @CookieValue(name = REFRESH_COOKIE_NAME, required = false) String refreshToken,
            @RequestHeader(name = "X-Requested-With", required = false) String xRequestedWith,
            HttpServletRequest httpRequest) {
        if (!"XMLHttpRequest".equals(xRequestedWith)) {
            throw new AccessDeniedException("Missing anti-CSRF header");
        }
        authService.logout(
                principal != null ? principal.userId() : null,
                principal != null ? principal.username() : null,
                refreshToken,
                resolveClientIp(httpRequest));
        ResponseCookie clear = buildRefreshCookie("", Duration.ZERO);
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, clear.toString())
                .build();
    }

    @GetMapping("/me")
    public UserProfileDto me(@AuthenticationPrincipal PcWatchPrincipal principal) {
        return UserProfileDto.from(principal);
    }

    @PostMapping("/change-password")
    public ResponseEntity<Void> changePassword(@AuthenticationPrincipal PcWatchPrincipal principal,
                                               @Valid @RequestBody ChangePasswordRequest request,
                                               HttpServletRequest httpRequest) {
        authService.changePassword(
                principal.userId(), request.currentPassword(), request.newPassword(), resolveClientIp(httpRequest));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/mfa/enroll")
    public AuthService.MfaEnrollmentResult enrollMfa(@AuthenticationPrincipal PcWatchPrincipal principal,
                                                     HttpServletRequest httpRequest) {
        return authService.enrollMfa(principal.userId(), resolveClientIp(httpRequest));
    }

    @PostMapping("/mfa/verify-activate")
    public ResponseEntity<Void> verifyAndActivateMfa(@AuthenticationPrincipal PcWatchPrincipal principal,
                                                     @Valid @RequestBody TotpCodeRequest request,
                                                     HttpServletRequest httpRequest) {
        authService.verifyAndActivateMfa(principal.userId(), request.totpCode(), resolveClientIp(httpRequest));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/mfa/deactivate")
    public ResponseEntity<Void> deactivateMfa(@AuthenticationPrincipal PcWatchPrincipal principal,
                                              @Valid @RequestBody DeactivateMfaRequest request,
                                              HttpServletRequest httpRequest) {
        authService.deactivateMfa(principal.userId(), request.password(), request.totpCode(), resolveClientIp(httpRequest));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/reauthenticate")
    public AuthService.ElevationResult reauthenticate(@AuthenticationPrincipal PcWatchPrincipal principal,
                                                      @Valid @RequestBody ReauthRequest request,
                                                      HttpServletRequest httpRequest) {
        return authService.reauthenticate(
                principal.userId(), request.password(), request.totpCode(), resolveClientIp(httpRequest));
    }

    private ResponseCookie buildRefreshCookie(String value, Duration maxAge) {
        return ResponseCookie.from(REFRESH_COOKIE_NAME, value)
                .httpOnly(true)
                .secure(properties.getSecurity().isCookieSecure())
                .sameSite("Strict")
                .path("/api/v1/auth")
                .maxAge(maxAge)
                .build();
    }

    private static String resolveClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    public record LoginRequest(@NotBlank String username, @NotBlank String password, String totpCode) {
    }

    public record ChangePasswordRequest(
            @NotBlank String currentPassword,
            @NotBlank @Size(min = 8, max = 128) String newPassword) {
    }

    public record TotpCodeRequest(@NotBlank String totpCode) {
    }

    public record DeactivateMfaRequest(@NotBlank String password, String totpCode) {
    }

    public record ReauthRequest(@NotBlank String password, String totpCode) {
    }

    public record UserProfileDto(
            UUID userId,
            String username,
            UUID departmentId,
            Set<RoleName> roles,
            Set<Permission> permissions,
            boolean mustChangePassword) {
        public static UserProfileDto from(PcWatchPrincipal p) {
            return new UserProfileDto(
                    p.userId(), p.username(), p.departmentId(),
                    p.roles(), p.permissions(), p.mustChangePassword());
        }
    }

    public record AuthTokenResponse(
            String accessToken,
            long expiresInSeconds,
            UserProfileDto user) {
        public static AuthTokenResponse from(String token, long ttl, PcWatchPrincipal p) {
            return new AuthTokenResponse(token, ttl, UserProfileDto.from(p));
        }
    }
}
