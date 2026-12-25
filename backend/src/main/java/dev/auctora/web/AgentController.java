package dev.auctora.web;

import dev.auctora.config.AuthUser;
import dev.auctora.service.AccessService;
import dev.auctora.service.AgentService;
import dev.auctora.service.AuditService;
import dev.auctora.service.TokenService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/workspaces/{workspaceId}/agents")
public class AgentController {
    private final AgentService agentService;
    private final AccessService accessService;
    private final TokenService tokenService;
    private final AuditService auditService;

    public AgentController(AgentService agentService, AccessService accessService, TokenService tokenService,
                           AuditService auditService) {
        this.agentService = agentService;
        this.accessService = accessService;
        this.tokenService = tokenService;
        this.auditService = auditService;
    }

    @GetMapping
    public List<AgentService.AgentView> list(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId) {
        accessService.requireMember(user.id(), workspaceId);
        return agentService.list(workspaceId);
    }

    @PostMapping
    public ResponseEntity<AgentService.AgentCreated> create(@AuthenticationPrincipal AuthUser user,
                                                            @PathVariable String workspaceId,
                                                            @RequestBody CreateAgentRequest request) {
        accessService.requireAdmin(user.id(), workspaceId);
        AgentService.AgentCreated created = agentService.create(workspaceId, user.id(), request.name(), request.description());
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @GetMapping("/{agentId}")
    public AgentService.AgentView get(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                      @PathVariable String agentId) {
        accessService.requireMember(user.id(), workspaceId);
        return agentService.get(workspaceId, agentId);
    }

    @PostMapping("/{agentId}/rotate-secret")
    public AgentService.AgentCreated rotate(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                            @PathVariable String agentId) {
        accessService.requireAdmin(user.id(), workspaceId);
        return agentService.rotateSecret(workspaceId, agentId);
    }

    @PostMapping("/{agentId}/disable")
    public AgentService.AgentView disable(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                          @PathVariable String agentId) {
        accessService.requireAdmin(user.id(), workspaceId);
        return agentService.disable(workspaceId, agentId);
    }

    @PostMapping("/{agentId}/enable")
    public AgentService.AgentView enable(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                         @PathVariable String agentId) {
        accessService.requireAdmin(user.id(), workspaceId);
        return agentService.enable(workspaceId, agentId);
    }

    /**
     * Convenience endpoint for testing the gateway by hand: mints a short-lived agent token whose
     * intent is the message the signed-in user is acting on.
     */
    @PostMapping("/{agentId}/token")
    public Map<String, Object> mintTestToken(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                             @PathVariable String agentId, @RequestBody TestTokenRequest request) {
        accessService.requireAdmin(user.id(), workspaceId);
        agentService.get(workspaceId, agentId);
        TokenService.MintedToken minted = tokenService.mintForUserIntent(workspaceId, agentId, user.id(),
                request.intent() == null || request.intent().isBlank() ? "Manual gateway test" : request.intent());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("accessToken", minted.accessToken());
        out.put("tokenType", "Bearer");
        out.put("expiresIn", minted.expiresIn());
        out.put("expiresAt", minted.expiresAt());
        out.put("agentId", minted.agentId());
        out.put("intentId", minted.intentId());
        return out;
    }

    public record CreateAgentRequest(String name, String description) {
    }

    public record TestTokenRequest(String intent) {
    }
}
