package dev.auctora.web;

import dev.auctora.config.AuthUser;
import dev.auctora.service.AccessService;
import dev.auctora.service.OidcSettingsService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** OWNER-managed OIDC/SSO IdP configuration (no env variables, no secrets returned). */
@RestController
@RequestMapping("/api/oidc")
public class OidcController {
    private final OidcSettingsService settings;
    private final AccessService access;

    public OidcController(OidcSettingsService settings, AccessService access) {
        this.settings = settings;
        this.access = access;
    }

    @GetMapping("/settings")
    public OidcSettingsService.PublicView get(@AuthenticationPrincipal AuthUser user) {
        access.requireInstanceAdmin(user.id());
        return settings.view();
    }

    @PutMapping("/settings")
    public OidcSettingsService.PublicView update(@AuthenticationPrincipal AuthUser user,
                                                 @RequestBody OidcSettingsService.Update request) {
        access.requireInstanceAdmin(user.id());
        return settings.update(request, user.id());
    }
}
