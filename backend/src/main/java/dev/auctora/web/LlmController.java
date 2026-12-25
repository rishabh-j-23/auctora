package dev.auctora.web;

import dev.auctora.config.AuthUser;
import dev.auctora.service.AccessService;
import dev.auctora.service.LlmService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/workspaces/{workspaceId}/llm")
public class LlmController {
    private final LlmService llmService;
    private final AccessService accessService;

    public LlmController(LlmService llmService, AccessService accessService) {
        this.llmService = llmService;
        this.accessService = accessService;
    }

    @GetMapping
    public LlmService.SettingsView get(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId) {
        accessService.requireMember(user.id(), workspaceId);
        return llmService.view(workspaceId);
    }

    @PutMapping
    public LlmService.SettingsView save(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                        @RequestBody SaveLlmRequest request) {
        accessService.requireAdmin(user.id(), workspaceId);
        return llmService.save(workspaceId, user.id(), request.provider(), request.model(), request.apiKey(),
                request.baseUrl());
    }

    @DeleteMapping
    public Map<String, Object> clear(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId) {
        accessService.requireAdmin(user.id(), workspaceId);
        llmService.clear(workspaceId);
        return Map.of("ok", true);
    }

    @PostMapping("/test")
    public Map<String, Object> test(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId) {
        accessService.requireAdmin(user.id(), workspaceId);
        String reply = llmService.testConnection(workspaceId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("reply", reply);
        return out;
    }

    public record SaveLlmRequest(String provider, String model, String apiKey, String baseUrl) {
    }
}
