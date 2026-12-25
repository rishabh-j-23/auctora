package dev.auctora.web;

import dev.auctora.config.AuthUser;
import dev.auctora.config.InstanceSettingsService;
import dev.auctora.oauth.OAuthBroker;
import dev.auctora.oauth.OAuthConnectorRegistry;
import dev.auctora.oauth.OAuthProviderConfigService;
import dev.auctora.service.AccessService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/** Human-admin OAuth connection flow; tokens are stored encrypted and never exposed to the browser. */
@RestController
@RequestMapping("/api")
public class OAuthController {
    private final OAuthBroker broker;
    private final OAuthConnectorRegistry registry;
    private final OAuthProviderConfigService providerConfig;
    private final AccessService access;
    private final dev.auctora.service.CredentialService credentials;

    public OAuthController(OAuthBroker broker, OAuthConnectorRegistry registry,
                           OAuthProviderConfigService providerConfig, AccessService access,
                           dev.auctora.service.CredentialService credentials) {
        this.broker = broker;
        this.registry = registry;
        this.providerConfig = providerConfig;
        this.access = access;
        this.credentials = credentials;
    }

    /** Configured OAuth providers (no secrets exposed); OWNER can add/update/delete providers. */
    @GetMapping("/oauth/providers")
    public java.util.List<Map<String, Object>> providers(@AuthenticationPrincipal AuthUser user) {
        access.requireInstanceAdmin(user.id());
        return providerConfig.list();
    }

    @org.springframework.web.bind.annotation.PutMapping("/oauth/providers/{name}")
    public Map<String, Object> upsertProvider(@AuthenticationPrincipal AuthUser user,
                                              @PathVariable String name,
                                              @RequestBody OAuthProviderConfigService.ProviderInput request) {
        access.requireInstanceAdmin(user.id());
        return providerConfig.upsert(name, request);
    }

    @org.springframework.web.bind.annotation.DeleteMapping("/oauth/providers/{name}")
    public Map<String, Object> deleteProvider(@AuthenticationPrincipal AuthUser user,
                                              @PathVariable String name) {
        access.requireInstanceAdmin(user.id());
        providerConfig.delete(name);
        return Map.of("deleted", true, "name", OAuthConnectorRegistry.normalize(name));
    }

    @PostMapping("/workspaces/{workspaceId}/oauth/{provider}/start")
    public OAuthBroker.StartResult start(@AuthenticationPrincipal AuthUser user,
                                         @PathVariable String workspaceId,
                                         @PathVariable String provider,
                                         HttpServletRequest request) {
        access.requireAdmin(user.id(), workspaceId);
        return broker.start(workspaceId, user.id(), provider, baseUrl(request));
    }

    @GetMapping("/oauth/callback")
    public Object callback(@RequestParam(required = false) String code,
                           @RequestParam(required = false) String state) {
        try {
            var result = broker.callback(code, state);
            String location = "/settings?oauth=connected&provider=" + encode(result.provider())
                    + "&credentialId=" + encode(result.credentialId());
            return org.springframework.http.ResponseEntity.status(HttpStatus.FOUND)
                    .header("Location", location).build();
        } catch (Exception ex) {
            String location = "/settings?oauth=error&reason=" + encode(
                    ex instanceof dev.auctora.common.ApiException api ? api.getCode() : "oauth_failed");
            return org.springframework.http.ResponseEntity.status(HttpStatus.FOUND)
                    .header("Location", location).build();
        }
    }

    @GetMapping("/workspaces/{workspaceId}/oauth")
    public List<Map<String, Object>> connections(@AuthenticationPrincipal AuthUser user,
                                                 @PathVariable String workspaceId) {
        access.requireMember(user.id(), workspaceId);
        return credentials.list(workspaceId).stream()
                .filter(c -> "OAUTH2".equals(c.kind()) && c.name().startsWith("OAuth "))
                .map(c -> Map.<String, Object>of(
                        "credentialId", c.id(),
                        "provider", c.name().replaceFirst("^OAuth ", "").split(":")[0],
                        "name", c.name(),
                        "hint", c.hint(),
                        "createdAt", c.createdAt()))
                .toList();
    }

    @DeleteMapping("/workspaces/{workspaceId}/oauth/{provider}")
    public Map<String, Object> disconnect(@AuthenticationPrincipal AuthUser user,
                                          @PathVariable String workspaceId,
                                          @PathVariable String provider) {
        access.requireAdmin(user.id(), workspaceId);
        broker.revokeAndDelete(workspaceId, provider);
        return Map.of("disconnected", true, "provider", OAuthConnectorRegistry.normalize(provider));
    }

    private static String baseUrl(HttpServletRequest request) {
        int port = request.getServerPort();
        String authority = request.getServerName()
                + ((port == 80 || port == 443) ? "" : ":" + port);
        return request.getScheme() + "://" + authority;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }
}
