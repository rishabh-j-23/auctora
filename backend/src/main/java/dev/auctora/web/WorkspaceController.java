package dev.auctora.web;

import dev.auctora.common.ApiException;
import dev.auctora.config.AuthUser;
import dev.auctora.service.AccessService;
import dev.auctora.service.AuthService;
import dev.auctora.service.DashboardService;
import dev.auctora.service.EventBus;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/workspaces")
public class WorkspaceController {
    private final AuthService authService;
    private final AccessService accessService;
    private final DashboardService dashboardService;
    private final EventBus eventBus;

    public WorkspaceController(AuthService authService, AccessService accessService, DashboardService dashboardService,
                               EventBus eventBus) {
        this.authService = authService;
        this.accessService = accessService;
        this.dashboardService = dashboardService;
        this.eventBus = eventBus;
    }

    @GetMapping
    public List<AuthService.WorkspaceView> list(@AuthenticationPrincipal AuthUser user) {
        return authService.listWorkspaces(user.id());
    }

    @PostMapping
    public org.springframework.http.ResponseEntity<AuthService.WorkspaceView> create(
            @AuthenticationPrincipal AuthUser user, @RequestBody CreateWorkspaceRequest request) {
        AuthService.WorkspaceView view = authService.createWorkspace(user.id(), request.name());
        return org.springframework.http.ResponseEntity.status(HttpStatus.CREATED).body(view);
    }

    @GetMapping("/{workspaceId}")
    public Map<String, Object> get(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId) {
        String role = accessService.requireMember(user.id(), workspaceId);
        AuthService.WorkspaceView found = authService.listWorkspaces(user.id()).stream()
                .filter(w -> w.id().equals(workspaceId)).findFirst()
                .orElseThrow(() -> ApiException.notFound("workspace_not_found", "Workspace not found."));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("workspace", found);
        out.put("role", role);
        out.put("members", authService.listMembers(workspaceId));
        return out;
    }

    @PatchMapping("/{workspaceId}")
    public Map<String, Object> rename(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                      @RequestBody RenameRequest request) {
        accessService.requireAdmin(user.id(), workspaceId);
        authService.renameWorkspace(workspaceId, request.name());
        AuthService.WorkspaceView found = authService.listWorkspaces(user.id()).stream()
                .filter(w -> w.id().equals(workspaceId)).findFirst()
                .orElseThrow(() -> ApiException.notFound("workspace_not_found", "Workspace not found."));
        return Map.of("workspace", found);
    }

    @GetMapping("/{workspaceId}/members")
    public List<AuthService.MemberView> members(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId) {
        accessService.requireMember(user.id(), workspaceId);
        return authService.listMembers(workspaceId);
    }

    @GetMapping("/{workspaceId}/overview")
    public Map<String, Object> overview(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId) {
        accessService.requireMember(user.id(), workspaceId);
        Map<String, Object> out = dashboardService.overview(workspaceId);
        out.put("role", accessService.findRole(user.id(), workspaceId).orElse(null));
        return out;
    }

    @GetMapping(value = "/{workspaceId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId) {
        accessService.requireMember(user.id(), workspaceId);
        return eventBus.subscribe(workspaceId);
    }

    public record CreateWorkspaceRequest(String name) {
    }

    public record RenameRequest(String name) {
    }
}
