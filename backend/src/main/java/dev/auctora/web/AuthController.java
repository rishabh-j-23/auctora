package dev.auctora.web;

import dev.auctora.config.AuthUser;
import dev.auctora.service.OidcSettingsService;
import dev.auctora.service.AuthService;
import dev.auctora.service.OidcLoginService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api")
public class AuthController {
    private final AuthService authService;
    private final OidcLoginService oidcLogin;
    private final OidcSettingsService oidc;

    public AuthController(AuthService authService, OidcLoginService oidcLogin, OidcSettingsService oidc) {
        this.authService = authService;
        this.oidcLogin = oidcLogin;
        this.oidc = oidc;
    }

    @GetMapping("/public/auth-options")
    public Map<String, Object> authOptions() {
        var view = oidc.view();
        return Map.of(
                "oidcEnabled", view.enabled(),
                "oidcLabel", view.loginLabel(),
                "oidcStartUrl", "/oauth2/authorization/oidc");
    }

    @PostMapping("/auth/oidc/exchange")
    public AuthService.AuthResult oidcExchange(@RequestBody OidcExchangeRequest request) {
        return oidcLogin.exchange(request == null ? null : request.code());
    }

    @PostMapping("/auth/signup")
    public AuthService.AuthResult signup(@Valid @RequestBody SignupRequest request) {
        return authService.signup(request.name(), request.email(), request.password(), request.workspaceName());
    }

    @PostMapping("/auth/login")
    public AuthService.AuthResult login(@Valid @RequestBody LoginRequest request) {
        return authService.login(request.email(), request.password());
    }

    @PostMapping("/auth/logout")
    public Map<String, Object> logout() {
        // Tokens are stateless; the client discards its token. Kept for API completeness.
        return Map.of("ok", true);
    }

    @GetMapping("/me")
    public AuthService.MeView me(@AuthenticationPrincipal AuthUser user) {
        return authService.me(user.id());
    }

    public record SignupRequest(@NotBlank(message = "is required") @Size(max = 120) String name,
                                @NotBlank(message = "is required") @Email(message = "must be a valid email") String email,
                                @NotBlank(message = "is required") @Size(min = 8, max = 200, message = "must be at least 8 characters") String password,
                                @Size(max = 100) String workspaceName) {
    }

    public record OidcExchangeRequest(String code) {
    }

    public record LoginRequest(@NotBlank(message = "is required") String email,
                               @NotBlank(message = "is required") String password) {
    }
}
