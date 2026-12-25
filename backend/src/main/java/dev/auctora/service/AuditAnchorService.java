package dev.auctora.service;

import dev.auctora.common.ApiException;
import dev.auctora.common.Ids;
import org.springframework.stereotype.Service;

/**
 * Signs the current audit chain head so an offsite verifier can detect truncation or
 * recomputation of the chain, even by someone with database write access.
 */
@Service
public class AuditAnchorService {
    public static final String SIGNATURE_CONTEXT = "audit-anchor-v1";

    private final AuditService audit;
    private final CryptoService crypto;

    public AuditAnchorService(AuditService audit, CryptoService crypto) {
        this.audit = audit;
        this.crypto = crypto;
    }

    public Anchor current(String workspaceId) {
        AuditService.VerifyResult verification = audit.verify(workspaceId);
        if (!verification.valid()) {
            throw ApiException.conflict("audit_chain_invalid", verification.message());
        }
        String signedAt = Ids.now().toString();
        String signature = crypto.sign(SIGNATURE_CONTEXT,
                canonical(workspaceId, verification.count(), verification.headHash(), signedAt));
        return new Anchor(workspaceId, verification.count(), verification.headHash(), signedAt,
                "HMAC-SHA256", signature);
    }

    public AnchorVerification verify(String workspaceId, AnchorSubmission submitted) {
        if (submitted == null || submitted.sequence() == null || submitted.headHash() == null
                || submitted.signedAt() == null || submitted.signature() == null) {
            throw ApiException.badRequest("invalid_anchor", "An anchor with sequence, headHash, signedAt and signature is required.");
        }
        boolean signatureValid = crypto.verifySignature(SIGNATURE_CONTEXT,
                canonical(workspaceId, submitted.sequence(), submitted.headHash(), submitted.signedAt()),
                submitted.signature());
        AuditService.VerifyResult current = audit.verify(workspaceId);
        boolean matchesCurrent = current.valid()
                && submitted.sequence() == current.count()
                && submitted.headHash().equals(current.headHash());
        String message = !signatureValid
                ? "Anchor signature does not match the workspace's signing key."
                : matchesCurrent
                        ? "Anchor signature valid and matches the current chain head."
                        : "Anchor signature valid, but the chain has changed since it was issued (possible truncation or new events).";
        return new AnchorVerification(signatureValid && matchesCurrent, signatureValid, matchesCurrent,
                current.count(), current.headHash(), message);
    }

    private String canonical(String workspaceId, long sequence, String headHash, String signedAt) {
        return "auctora-audit-anchor-v1|" + workspaceId + "|" + sequence + "|" + headHash + "|" + signedAt;
    }

    public record Anchor(String workspaceId, long sequence, String headHash, String signedAt,
                         String algorithm, String signature) {
    }

    public record AnchorSubmission(Long sequence, String headHash, String signedAt, String signature) {
    }

    public record AnchorVerification(boolean valid, boolean signatureValid, boolean matchesCurrentHead,
                                     long currentSequence, String currentHeadHash, String message) {
    }
}
