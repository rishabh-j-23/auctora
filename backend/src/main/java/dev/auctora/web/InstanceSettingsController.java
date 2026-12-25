package dev.auctora.web;

import dev.auctora.config.AuthUser;
import dev.auctora.config.InstanceSettingsService;
import dev.auctora.service.AccessService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Dashboard-editable instance configuration (environment variables supply the initial defaults). */
@RestController
@RequestMapping("/api/settings")
public class InstanceSettingsController {
    private final InstanceSettingsService settings;
    private final AccessService access;

    public InstanceSettingsController(InstanceSettingsService settings, AccessService access) {
        this.settings = settings;
        this.access = access;
    }

    @GetMapping
    public InstanceSettingsService.SettingsView get(@AuthenticationPrincipal AuthUser user) {
        access.requireInstanceAdmin(user.id());
        return settings.view();
    }

    @PutMapping
    public InstanceSettingsService.SettingsView update(@AuthenticationPrincipal AuthUser user,
                                                       @RequestBody InstanceSettingsService.SettingsUpdate request) {
        access.requireInstanceAdmin(user.id());
        return settings.update(request, user.id());
    }
}
