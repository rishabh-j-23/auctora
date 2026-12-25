package dev.auctora.web;

import dev.auctora.common.ApiException;
import dev.auctora.service.ActionService;
import dev.auctora.service.ApprovalService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Agent-facing REST gateway. Authenticated with an agent bearer token minted at /api/v1/tokens
 * (or by the Playground on behalf of a signed-in user).
 */
@RestController
@RequestMapping("/gateway/v1")
public class GatewayController {
    private final ActionService actionService;
    private final ApprovalService approvalService;

    public GatewayController(ActionService actionService, ApprovalService approvalService) {
        this.actionService = actionService;
        this.approvalService = approvalService;
    }

    @PostMapping("/actions")
    public ResponseEntity<ActionService.ActionOutcome> execute(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody ActionRequest request) {
        String token = bearer(authorization);
        if (request == null || request.tool() == null || request.tool().isBlank()) {
            throw ApiException.badRequest("invalid_request", "A tool name is required.");
        }
        ActionService.ActionOutcome outcome = actionService.execute(token, request.tool(),
                request.arguments() == null ? Map.of() : request.arguments(), false);
        return switch (outcome.decision()) {
            case "ALLOW" -> ResponseEntity.ok(outcome);
            case "ASK" -> ResponseEntity.status(HttpStatus.ACCEPTED).body(outcome);
            default -> ResponseEntity.status(HttpStatus.FORBIDDEN).body(outcome);
        };
    }

    @GetMapping("/approvals/{approvalId}")
    public ApprovalService.ApprovalView approvalStatus(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @PathVariable String approvalId) {
        ActionService.GatewayClaims claims = actionService.verifyAgentToken(bearer(authorization));
        ApprovalService.ApprovalView view = approvalService.get(claims.workspaceId(), approvalId);
        if (!view.agentId().equals(claims.agentId())) {
            throw ApiException.notFound("approval_not_found", "Approval request not found.");
        }
        return view;
    }

    private static String bearer(String header) {
        if (header == null || !header.startsWith("Bearer ")) {
            throw ApiException.unauthorized("missing_token", "Provide an Authorization: Bearer <agent token> header.");
        }
        String token = header.substring(7).trim();
        if (token.isEmpty()) {
            throw ApiException.unauthorized("missing_token", "Provide an Authorization: Bearer <agent token> header.");
        }
        return token;
    }

    public record ActionRequest(String tool, Map<String, Object> arguments, String idempotencyKey) {
    }
}
