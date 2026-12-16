package com.sp3.foundry.platform.identity.auth;

import com.sp3.foundry.platform.common.api.ApiError;
import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.identity.IdentityProperties;
import com.sp3.foundry.platform.identity.auth.AuthDtos.AcceptInvitationRequest;
import com.sp3.foundry.platform.identity.auth.AuthDtos.ChangePasswordRequest;
import com.sp3.foundry.platform.identity.auth.AuthDtos.LoginRequest;
import com.sp3.foundry.platform.identity.auth.AuthDtos.LoginResponse;
import com.sp3.foundry.platform.identity.auth.AuthDtos.MeResponse;
import com.sp3.foundry.platform.identity.jwt.AccessTokenService;
import com.sp3.foundry.platform.security.ActorResolver;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.Duration;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Authentication API (EPIC-02). The refresh token lives only in an HttpOnly, SameSite=Strict cookie scoped to this
 * path; the access token is returned in the body for the SPA to keep in memory. Refresh and logout additionally
 * require a custom request header, which a cross-site form cannot send (CSRF defence for the cookie endpoints).
 */
@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Authentication", description = "Sign-in, token refresh, sign-out, password change and invitation acceptance (EPIC-02)")
public class AuthController {

    static final String REFRESH_COOKIE = "sp3_refresh";
    static final String COOKIE_PATH = "/api/v1/auth";
    static final String CSRF_HEADER = "X-Requested-With";
    static final String CSRF_VALUE = "XMLHttpRequest";

    private final AuthService service;
    private final ActorResolver actors;
    private final IdentityProperties properties;

    public AuthController(AuthService service, ActorResolver actors, IdentityProperties properties) {
        this.service = service;
        this.actors = actors;
        this.properties = properties;
    }

    @PostMapping("/login")
    @Operation(summary = "Sign in with e-mail and password",
            description = "Public. Every credential failure returns the same 401. 409 TENANT_SELECTION_REQUIRED when the "
                    + "user belongs to several tenants and no tenantId was given.")
    @ApiResponse(responseCode = "401", description = "Invalid credentials", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public ResponseEntity<LoginResponse> login(@Valid @RequestBody LoginRequest request) {
        AuthService.Session session = service.login(request.email(), request.password(), request.tenantId());
        return withRefreshCookie(session);
    }

    @PostMapping("/refresh")
    @Operation(summary = "Rotate the refresh token and issue a new access token",
            description = "Public but needs the refresh cookie and the X-Requested-With: XMLHttpRequest header. "
                    + "Re-using an already rotated token revokes the whole session family.")
    public ResponseEntity<LoginResponse> refresh(
            @CookieValue(name = REFRESH_COOKIE, required = false) String refreshToken,
            @RequestHeader(name = CSRF_HEADER, required = false) String csrf) {
        requireCsrfHeader(csrf);
        return withRefreshCookie(service.refresh(refreshToken));
    }

    @PostMapping("/logout")
    @Operation(summary = "End the session", description = "Public; revokes the session family of the refresh cookie and clears it.")
    public ResponseEntity<Void> logout(
            @CookieValue(name = REFRESH_COOKIE, required = false) String refreshToken,
            @RequestHeader(name = CSRF_HEADER, required = false) String csrf) {
        requireCsrfHeader(csrf);
        service.logout(refreshToken);
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO).toString()).build();
    }

    @GetMapping("/me")
    @SecurityRequirement(name = "bearerAuth")
    @Operation(summary = "Current user, tenant, roles and effective permissions",
            description = "For the UI to adapt itself. The server still authorises every request on its own.")
    public MeResponse me() {
        return service.me(actors.requireActorId(), activeTenant())
                .map(MeResponse::from)
                .orElseThrow(() -> ApiException.unauthorized("UNAUTHENTICATED", "Authentication is required."));
    }

    @PostMapping("/change-password")
    @SecurityRequirement(name = "bearerAuth")
    @Operation(summary = "Change the own password",
            description = "Any authenticated user, including one who must change the password first. Ends all sessions.")
    public ResponseEntity<Void> changePassword(@Valid @RequestBody ChangePasswordRequest request) {
        service.changePassword(actors.requireActorId(), activeTenant(), request.currentPassword(), request.newPassword());
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO).toString()).build();
    }

    @PostMapping("/invitations/accept")
    @Operation(summary = "Activate an invited account by setting a password",
            description = "Public. Unknown, used, revoked and expired invitations all return the same 400 INVITATION_INVALID.")
    public ResponseEntity<Void> acceptInvitation(@Valid @RequestBody AcceptInvitationRequest request) {
        service.acceptInvitation(request.token(), request.password());
        return ResponseEntity.noContent().build();
    }

    private ResponseEntity<LoginResponse> withRefreshCookie(AuthService.Session session) {
        LoginResponse body = new LoginResponse(session.accessToken().value(), "Bearer",
                session.accessToken().expiresInSeconds(), session.user().mustChangePassword(), MeResponse.from(session.user()));
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie(session.refreshSecret(), properties.refreshIdleTtl()).toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(body);
    }

    private ResponseCookie cookie(String value, Duration maxAge) {
        return ResponseCookie.from(REFRESH_COOKIE, value)
                .httpOnly(true)
                .secure(properties.refreshCookieSecure())
                .sameSite("Strict")
                .path(COOKIE_PATH)
                .maxAge(maxAge)
                .build();
    }

    private static void requireCsrfHeader(String header) {
        if (!CSRF_VALUE.equals(header)) {
            throw ApiException.forbidden("FORBIDDEN", "You do not have permission to perform this action.");
        }
    }

    /** The active tenant of the verified token (null for platform operators). */
    private static UUID activeTenant() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof Jwt jwt) {
            String tid = jwt.getClaimAsString(AccessTokenService.CLAIM_TENANT);
            return tid == null ? null : UUID.fromString(tid);
        }
        return null;
    }
}
