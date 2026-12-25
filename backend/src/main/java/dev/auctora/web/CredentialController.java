package dev.auctora.web;

import dev.auctora.config.AuthUser;
import dev.auctora.service.AccessService;
import dev.auctora.service.CredentialService;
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

@RestController
@RequestMapping("/api/workspaces/{workspaceId}/credentials")
public class CredentialController {
    private final CredentialService credentialService;
    private final AccessService accessService;

    public CredentialController(CredentialService credentialService, AccessService accessService) {
        this.credentialService = credentialService;
        this.accessService = accessService;
    }

    @GetMapping
    public List<CredentialService.CredentialView> list(@AuthenticationPrincipal AuthUser user,
                                                       @PathVariable String workspaceId) {
        accessService.requireMember(user.id(), workspaceId);
        return credentialService.list(workspaceId);
    }

    @PostMapping
    public ResponseEntity<CredentialService.CredentialView> create(@AuthenticationPrincipal AuthUser user,
                                                                   @PathVariable String workspaceId,
                                                                   @RequestBody CreateCredentialRequest request) {
        accessService.requireAdmin(user.id(), workspaceId);
        CredentialService.CredentialView view = credentialService.create(workspaceId, request.name(), request.kind(),
                request.value());
        return ResponseEntity.status(HttpStatus.CREATED).body(view);
    }

    @DeleteMapping("/{credentialId}")
    public ResponseEntity<Void> delete(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                       @PathVariable String credentialId) {
        accessService.requireAdmin(user.id(), workspaceId);
        credentialService.delete(workspaceId, credentialId);
        return ResponseEntity.noContent().build();
    }

    public record CreateCredentialRequest(String name, String kind, String value) {
    }
}
