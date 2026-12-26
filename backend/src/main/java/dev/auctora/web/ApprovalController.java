package dev.auctora.web;

import dev.auctora.config.AuthUser;
import dev.auctora.service.AccessService;
import dev.auctora.service.ApprovalService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/workspaces/{workspaceId}/approvals")
public class ApprovalController {
    private final ApprovalService approvalService;
    private final AccessService accessService;

    public ApprovalController(ApprovalService approvalService, AccessService accessService) {
        this.approvalService = approvalService;
        this.accessService = accessService;
    }

    @GetMapping
    public List<ApprovalService.ApprovalView> list(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                                   @RequestParam(required = false) String status) {
        accessService.requireMember(user.id(), workspaceId);
        return approvalService.list(workspaceId, status);
    }

    @GetMapping("/{approvalId}")
    public ApprovalService.ApprovalView get(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                            @PathVariable String approvalId) {
        accessService.requireMember(user.id(), workspaceId);
        return approvalService.get(workspaceId, approvalId);
    }

    @PostMapping("/{approvalId}/approve")
    public ApprovalService.ApprovalView approve(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                                @PathVariable String approvalId, @RequestBody(required = false) DecisionRequest request) {
        String role = accessService.requireAdmin(user.id(), workspaceId);
        approvalService.expireStale(workspaceId);
        return approvalService.decide(workspaceId, approvalId, user.id(), role, true,
                request == null ? null : request.note());
    }

    @PostMapping("/{approvalId}/deny")
    public ApprovalService.ApprovalView deny(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                             @PathVariable String approvalId, @RequestBody(required = false) DecisionRequest request) {
        String role = accessService.requireAdmin(user.id(), workspaceId);
        approvalService.expireStale(workspaceId);
        return approvalService.decide(workspaceId, approvalId, user.id(), role, false,
                request == null ? null : request.note());
    }

    public record DecisionRequest(String note) {
    }
}
