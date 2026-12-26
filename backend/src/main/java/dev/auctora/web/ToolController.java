package dev.auctora.web;

import com.fasterxml.jackson.databind.JsonNode;
import dev.auctora.common.ApiException;
import dev.auctora.config.AuthUser;
import dev.auctora.service.AccessService;
import dev.auctora.service.ToolService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/workspaces/{workspaceId}/tools")
public class ToolController {
    private final ToolService toolService;
    private final AccessService accessService;
    private final JdbcClient jdbc;

    public ToolController(ToolService toolService, AccessService accessService, JdbcClient jdbc) {
        this.toolService = toolService;
        this.accessService = accessService;
        this.jdbc = jdbc;
    }

    @GetMapping
    public List<ToolService.ToolView> list(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId) {
        accessService.requireMember(user.id(), workspaceId);
        return toolService.list(workspaceId);
    }

    @PostMapping
    public ToolService.ToolView create(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                       @RequestBody ToolRequest request) {
        accessService.requireAdmin(user.id(), workspaceId);
        return toolService.create(workspaceId, user.id(), toInput(request));
    }

    @PutMapping("/{toolId}")
    public ToolService.ToolView update(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                       @PathVariable String toolId, @RequestBody ToolRequest request) {
        accessService.requireAdmin(user.id(), workspaceId);
        return toolService.update(workspaceId, user.id(), toolId, toInput(request));
    }

    @DeleteMapping("/{toolId}")
    public Map<String, Object> delete(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                      @PathVariable String toolId) {
        accessService.requireAdmin(user.id(), workspaceId);
        toolService.delete(workspaceId, user.id(), toolId);
        return Map.of("ok", true);
    }

    @PatchMapping("/{toolId}")
    public ToolService.ToolView update(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                       @PathVariable String toolId, @RequestBody UpdateToolRequest request) {
        accessService.requireAdmin(user.id(), workspaceId);
        ToolService.ToolRow existing = toolService.byId(workspaceId, toolId);
        if (request.enabled() == null) {
            throw ApiException.badRequest("invalid_tool", "Nothing to update.");
        }
        jdbc.sql("UPDATE tools SET enabled = :enabled WHERE workspace_id = :ws AND id = :id")
                .param("enabled", request.enabled())
                .param("ws", workspaceId)
                .param("id", existing.id())
                .update();
        return toolService.list(workspaceId).stream().filter(t -> t.id().equals(toolId)).findFirst()
                .orElseThrow(() -> ApiException.notFound("tool_not_found", "Tool not found."));
    }

    private static ToolService.ToolInput toInput(ToolRequest r) {
        if (r == null) {
            return null;
        }
        return new ToolService.ToolInput(r.name(), r.title(), r.description(), r.category(), r.riskLevel(),
                r.inputSchema(), r.credentialId(), r.enabled(), r.targetUrl(), r.httpMethod());
    }

    public record ToolRequest(String name, String title, String description, String category, String riskLevel,
                              JsonNode inputSchema, String credentialId, Boolean enabled, String targetUrl,
                              String httpMethod) {
    }

    public record UpdateToolRequest(Boolean enabled) {
    }
}
