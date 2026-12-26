package dev.auctora.service;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.KeyType;
import com.nimbusds.jose.jwk.ThumbprintUtils;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import dev.auctora.common.ApiException;
import dev.auctora.config.InstanceSettingsService;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Verifies RFC 9449-style ES256 (P-256) DPoP proofs during agent token exchange and returns the
 * RFC 7638 JWK thumbprint bound into the agent token's {@code dpop_jkt} claim.
 * Gateway requests are verified by {@link dev.auctora.config.DpopVerificationFilter} against
 * {@code dpop_jkt} with fresh {@code htm}, {@code htu}, {@code ath} and single-use {@code jti}.
 */
@Service
public class DpopService {
    private static final long MAX_CLOCK_SKEW_SECONDS = 300;
    private static final long REPLAY_TTL_SECONDS = 600;

    private final InstanceSettingsService settings;
    private final ConcurrentHashMap<String, Long> seenProofs = new ConcurrentHashMap<>();

    public DpopService(InstanceSettingsService settings) {
        this.settings = settings;
    }

    public boolean enabled() {
        return settings.get().dpopEnabled();
    }

    /** Verifies a DPoP proof; when {@code accessToken} is set, checks the RFC 9449 {@code ath} claim. */
    public String verify(String proof, String method, String url, String accessToken) {
        if (!enabled()) {
            return null;
        }
        if (proof == null || proof.isBlank()) {
            throw ApiException.unauthorized("dpop_required", "A DPoP proof is required.");
        }
        try {
            SignedJWT signed = SignedJWT.parse(proof);
            JWSHeader header = signed.getHeader();
            if (!new JOSEObjectType("dpop+jwt").equals(header.getType())
                    || !JWSAlgorithm.ES256.equals(header.getAlgorithm())) {
                throw invalidProof("DPoP proof must be a dpop+jwt signed with ES256.");
            }
            JWK jwk = header.getJWK();
            if (jwk == null || !KeyType.EC.equals(jwk.getKeyType())) {
                throw invalidProof("DPoP proof must embed an EC public key.");
            }
            ECKey publicKey = jwk.toECKey();
            if (publicKey == null || !Curve.P_256.equals(publicKey.getCurve()) || publicKey.getD() != null) {
                throw invalidProof("DPoP proof must embed a public P-256 key.");
            }
            if (!signed.verify(new ECDSAVerifier(publicKey.toECPublicKey()))) {
                throw invalidProof("DPoP proof signature is invalid.");
            }

            JWTClaimsSet claims = signed.getJWTClaimsSet();
            if (!method.equalsIgnoreCase(claims.getStringClaim("htm"))) {
                throw invalidProof("DPoP proof HTTP method mismatch.");
            }
            if (!normalizeUrl(url).equals(claims.getStringClaim("htu"))) {
                throw invalidProof("DPoP proof HTTP URI mismatch.");
            }
            Date issuedAt = claims.getIssueTime();
            long now = Instant.now().getEpochSecond();
            long iat = issuedAt == null ? 0 : issuedAt.toInstant().getEpochSecond();
            if (issuedAt == null || Math.abs(now - iat) > MAX_CLOCK_SKEW_SECONDS) {
                throw invalidProof("DPoP proof timestamp is missing or outside the allowed window.");
            }
            String jti = claims.getJWTID();
            if (jti == null || jti.isBlank()) {
                throw invalidProof("DPoP proof is missing its jti.");
            }
            if (seenProofs.size() > 10_000) {
                evictExpired(now);
            }
            if (seenProofs.putIfAbsent(jti, now) != null) {
                throw invalidProof("DPoP proof replay detected.");
            }
            if (accessToken != null
                    && !CryptoService.constantTimeEquals(accessTokenHash(accessToken), claims.getStringClaim("ath"))) {
                throw invalidProof("DPoP proof is not bound to the presented access token.");
            }
            return ThumbprintUtils.compute(publicKey).toString();
        } catch (ApiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw invalidProof("DPoP proof is malformed or invalid.");
        }
    }

    public static String accessTokenHash(String accessToken) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(JwtService.sha256(accessToken.getBytes(StandardCharsets.US_ASCII)));
    }

    /** Extracts the sender-constrained key thumbprint from an agent token's {@code dpop_jkt} claim. */
    public static String thumbprintFromToken(org.springframework.security.oauth2.jwt.Jwt jwt) {
        String jkt = jwt.getClaimAsString("dpop_jkt");
        return jkt == null || jkt.isBlank() ? null : jkt;
    }

    private void evictExpired(long now) {
        seenProofs.entrySet().removeIf(e -> now - e.getValue() > REPLAY_TTL_SECONDS);
    }

    private static String normalizeUrl(String url) {
        int end = url.length();
        int query = url.indexOf('?');
        if (query >= 0) end = Math.min(end, query);
        int fragment = url.indexOf('#');
        if (fragment >= 0) end = Math.min(end, fragment);
        return url.substring(0, end);
    }

    private static ApiException invalidProof(String message) {
        return ApiException.unauthorized("invalid_dpop_proof", message);
    }
}
