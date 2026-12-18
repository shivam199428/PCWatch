package com.pcwatch.backend.user;

import com.pcwatch.backend.auth.PcWatchPrincipal;
import com.pcwatch.backend.auth.RoleName;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/users")
@PreAuthorize("hasAuthority('PERM_MANAGE_USERS')")
public class UserAdminController {

    private final UserAdminService userAdminService;

    public UserAdminController(UserAdminService userAdminService) {
        this.userAdminService = userAdminService;
    }

    @GetMapping
    public List<UserRepository.UserSummary> listUsers() {
        return userAdminService.listUsers();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public UserRepository.UserSummary createUser(@AuthenticationPrincipal PcWatchPrincipal principal,
                                                 @Valid @RequestBody CreateUserRequest request,
                                                 HttpServletRequest httpRequest) {
        return userAdminService.createUser(
                principal.userId(),
                principal.username(),
                request.username(),
                request.email(),
                request.initialPassword(),
                request.fullName(),
                request.departmentId(),
                request.roles(),
                httpRequest.getRemoteAddr());
    }

    @PatchMapping("/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateUser(@AuthenticationPrincipal PcWatchPrincipal principal,
                           @PathVariable UUID userId,
                           @Valid @RequestBody UpdateUserRequest request,
                           HttpServletRequest httpRequest) {
        userAdminService.updateUserStatusAndRoles(
                principal.userId(),
                principal.username(),
                userId,
                request.active(),
                request.roles(),
                httpRequest.getRemoteAddr());
    }

    public record CreateUserRequest(
            @NotBlank @Size(min = 3, max = 64) String username,
            @NotBlank @Email String email,
            @NotBlank @Size(min = 8, max = 128) String initialPassword,
            String fullName,
            UUID departmentId,
            @NotEmpty Set<RoleName> roles) {
    }

    public record UpdateUserRequest(Boolean active, Set<RoleName> roles) {
    }
}
