package dev.auctora.web;

import dev.auctora.config.AuthUser;
import dev.auctora.service.AccessService;
import dev.auctora.service.PlaygroundService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/workspaces/{workspaceId}")
public class PlaygroundController {
    private final PlaygroundService playgroundService;
    private final AccessService accessService;

    public PlaygroundController(PlaygroundService playgroundService, AccessService accessService) {
        this.playgroundService = playgroundService;
        this.accessService = accessService;
    }

    @GetMapping("/playground/scenarios")
    public Map<String, Object> scenarios(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId) {
        accessService.requireMember(user.id(), workspaceId);
        return playgroundService.scenarioCatalog(workspaceId);
    }

    @GetMapping("/playground/sessions")
    public List<PlaygroundService.SessionSummary> list(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId) {
        accessService.requireMember(user.id(), workspaceId);
        return playgroundService.list(workspaceId, user.id());
    }

    @PostMapping("/playground/sessions")
    public ResponseEntity<PlaygroundService.SessionView> create(@AuthenticationPrincipal AuthUser user,
                                                                @PathVariable String workspaceId,
                                                                @RequestBody(required = false) CreateSessionRequest request) {
        String role = accessService.requireMember(user.id(), workspaceId);
        PlaygroundService.SessionView view = playgroundService.create(workspaceId, user.id(),
                request == null ? null : request.agentId(), request == null ? null : request.title(),
                AccessService.isAdmin(role));
        return ResponseEntity.status(HttpStatus.CREATED).body(view);
    }

    @GetMapping("/playground/sessions/{sessionId}")
    public PlaygroundService.SessionView get(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                             @PathVariable String sessionId) {
        accessService.requireMember(user.id(), workspaceId);
        return playgroundService.get(workspaceId, user.id(), sessionId);
    }

    @DeleteMapping("/playground/sessions/{sessionId}")
    public ResponseEntity<Void> delete(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                       @PathVariable String sessionId) {
        accessService.requireMember(user.id(), workspaceId);
        playgroundService.delete(workspaceId, user.id(), sessionId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/playground/sessions/{sessionId}/scenarios/{scenarioId}")
    public PlaygroundService.SessionView runScenario(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                                     @PathVariable String sessionId, @PathVariable String scenarioId) {
        String role = accessService.requireMember(user.id(), workspaceId);
        return playgroundService.runScenario(workspaceId, user.id(), sessionId, scenarioId,
                AccessService.isAdmin(role));
    }

    @PostMapping("/playground/sessions/{sessionId}/messages")
    public PlaygroundService.SessionView sendMessage(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                                     @PathVariable String sessionId, @RequestBody MessageRequest request) {
        accessService.requireMember(user.id(), workspaceId);
        return playgroundService.sendMessage(workspaceId, user.id(), sessionId, request.content());
    }

    @PostMapping("/playground/sessions/{sessionId}/decision")
    public PlaygroundService.SessionView decide(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                                @PathVariable String sessionId, @RequestBody DecisionRequest request) {
        String role = accessService.requireMember(user.id(), workspaceId);
        return playgroundService.decide(workspaceId, user.id(), role, sessionId, Boolean.TRUE.equals(request.approve()),
                request.note());
    }

    @PostMapping("/playground/sessions/{sessionId}/resume")
    public PlaygroundService.SessionView resume(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                                @PathVariable String sessionId) {
        accessService.requireMember(user.id(), workspaceId);
        return playgroundService.resume(workspaceId, user.id(), sessionId);
    }

    @GetMapping("/demo")
    public Map<String, Object> demoStatus(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId) {
        accessService.requireMember(user.id(), workspaceId);
        return playgroundService.demoStatus(workspaceId);
    }

    @DeleteMapping("/demo")
    public Map<String, Object> deleteDemo(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId) {
        accessService.requireAdmin(user.id(), workspaceId);
        return playgroundService.deleteDemoData(workspaceId, user.id());
    }

    @PostMapping("/demo/reset")
    public Map<String, Object> resetDemo(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId) {
        accessService.requireAdmin(user.id(), workspaceId);
        return playgroundService.resetDemoData(workspaceId, user.id());
    }

    public record CreateSessionRequest(String agentId, String title) {
    }

    public record MessageRequest(String content) {
    }

    public record DecisionRequest(Boolean approve, String note) {
    }
}
