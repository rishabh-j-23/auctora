package dev.auctora.web;

import com.nimbusds.jwt.JWTClaimsSet;
import dev.auctora.common.ApiException;
import dev.auctora.common.Ids;
import dev.auctora.service.ActionService;
import dev.auctora.service.ApprovalService;
import dev.auctora.service.AuditService;
import dev.auctora.service.DpopService;
import dev.auctora.service.JwtService;
import dev.auctora.service.TokenService;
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
    private final TokenService tokenService;
    private final AuditService auditService;
    private final JwtService jwtService;

    public GatewayController(ActionService actionService, ApprovalService approvalService,
                             TokenService tokenService, AuditService auditService, JwtService jwtService) {
        this.actionService = actionService;
        this.approvalService = approvalService;
        this.tokenService = tokenService;
        this.auditService = auditService;
        this.jwtService = jwtService;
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

    /** Mints a scoped child token for another agent in the same workspace (M3.1 delegation). */
    @PostMapping("/delegate")
    public TokenService.DelegatedToken delegate(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody DelegateRequest request) {
        String raw = bearer(authorization);
        ActionService.GatewayClaims claims = actionService.verifyAgentToken(raw);
        String dpopJkt = null;
        try {
            JWTClaimsSet parentClaims = jwtService.parse(raw);
            dpopJkt = parentClaims.getStringClaim("dpop_jkt");
        } catch (java.text.ParseException ignored) {
            // DPoP is disabled; no binding claim to inherit.
        }
        return tokenService.delegate(claims.workspaceId(), tokenService.findToken(claims.jti()),
                request == null ? null : request.childAgentId(),
                request == null ? null : request.intent(), dpopJkt);
    }

    /** Revokes a delegated token and every descendant in its subtree. */
    @PostMapping("/tokens/revoke")
    public Map<String, Object> revokeDelegated(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody RevokeRequest request) {
        ActionService.GatewayClaims claims = actionService.verifyAgentToken(bearer(authorization));
        if (request == null || request.jti() == null || request.jti().isBlank()) {
            throw ApiException.badRequest("invalid_request", "A jti is required.");
        }
        TokenService.TokenRecord target = tokenService.findToken(request.jti());
        if (!target.workspaceId().equals(claims.workspaceId())
                || !target.familyId().equals(claims.familyId())) {
            throw ApiException.notFound("token_not_found", "Token not found.");
        }
        if (target.jti().equals(claims.jti())) {
            throw ApiException.badRequest("invalid_revoke", "Use agent disable to revoke the root token.");
        }
        int revoked = tokenService.revokeTree(target.jti(), claims.workspaceId(), Ids.now());
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("jti", target.jti());
        payload.put("revokedCount", revoked);
        payload.put("byAgentId", claims.agentId());
        auditService.log(claims.workspaceId(), "token.revoked", payload);
        return Map.of("jti", target.jti(), "revoked", revoked);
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

    public record DelegateRequest(String childAgentId, String intent) {
    }

    public record RevokeRequest(String jti) {
    }
}
