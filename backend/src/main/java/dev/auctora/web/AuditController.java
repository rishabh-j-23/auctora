package dev.auctora.web;

import dev.auctora.config.AuthUser;
import dev.auctora.service.AccessService;
import dev.auctora.service.AuditAnchorService;
import dev.auctora.service.AuditService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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
@RequestMapping("/api/workspaces/{workspaceId}/audit")
public class AuditController {
    private final AuditService auditService;
    private final AuditAnchorService anchorService;
    private final AccessService accessService;

    public AuditController(AuditService auditService, AuditAnchorService anchorService,
                           AccessService accessService) {
        this.auditService = auditService;
        this.anchorService = anchorService;
        this.accessService = accessService;
    }

    @GetMapping
    public List<AuditService.AuditEventView> list(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                                 @RequestParam(defaultValue = "100") int limit,
                                                 @RequestParam(required = false) String type) {
        accessService.requireMember(user.id(), workspaceId);
        List<AuditService.AuditEventView> events = auditService.list(workspaceId, limit);
        if (type == null || type.isBlank()) {
            return events;
        }
        return events.stream().filter(e -> e.type().equals(type)).toList();
    }

    @GetMapping("/{eventId}")
    public AuditService.AuditEventView get(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                           @PathVariable String eventId) {
        accessService.requireMember(user.id(), workspaceId);
        return auditService.get(workspaceId, eventId);
    }

    @PostMapping("/verify")
    public AuditService.VerifyResult verify(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId) {
        accessService.requireMember(user.id(), workspaceId);
        return auditService.verify(workspaceId);
    }

    /** Signed snapshot of the current chain head for offsite anchoring / tamper detection. */
    @GetMapping("/anchor")
    public AuditAnchorService.Anchor anchor(@AuthenticationPrincipal AuthUser user,
                                            @PathVariable String workspaceId) {
        accessService.requireMember(user.id(), workspaceId);
        return anchorService.current(workspaceId);
    }

    /** Verifies a previously stored anchor's signature and whether it still matches the chain head. */
    @PostMapping("/anchor/verify")
    public AuditAnchorService.AnchorVerification verifyAnchor(@AuthenticationPrincipal AuthUser user,
                                                              @PathVariable String workspaceId,
                                                              @RequestBody AuditAnchorService.AnchorSubmission submission) {
        accessService.requireMember(user.id(), workspaceId);
        return anchorService.verify(workspaceId, submission);
    }

    @GetMapping(value = "/export", produces = "application/x-ndjson")
    public ResponseEntity<String> export(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId) {
        accessService.requireMember(user.id(), workspaceId);
        String body = auditService.exportJsonl(workspaceId);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"auctora-audit-" + workspaceId + ".jsonl\"")
                .contentType(MediaType.parseMediaType("application/x-ndjson"))
                .body(body);
    }
}
