package dev.auctora.web;

import dev.auctora.common.ApiException;
import dev.auctora.config.AuthUser;
import dev.auctora.service.AccessService;
import dev.auctora.service.ToolService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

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

    public record UpdateToolRequest(Boolean enabled) {
    }
}
