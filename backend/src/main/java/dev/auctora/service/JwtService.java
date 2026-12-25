package dev.auctora.service;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import dev.auctora.common.ApiException;
import dev.auctora.common.Ids;
import dev.auctora.config.AppProperties;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.ParseException;
import java.time.Instant;
import java.util.Date;
import java.util.Map;

@Service
public class JwtService {
    public static final String ISSUER = "auctora";
    public static final String TYPE_HUMAN = "human";
    public static final String TYPE_AGENT = "agent";

    private final byte[] key;
    private final MACSigner signer;
    private final MACVerifier verifier;

    public JwtService(AppProperties properties) {
        this.key = sha256(properties.getJwtSecret().getBytes(StandardCharsets.UTF_8));
        try {
            this.signer = new MACSigner(key);
            this.verifier = new MACVerifier(key);
        } catch (JOSEException e) {
            throw new IllegalStateException("Could not initialize JWT signer", e);
        }
    }

    /** The HS256 key shared by token signing and Spring Security's {@code NimbusJwtDecoder}. */
    public SecretKey signingKey() {
        return new SecretKeySpec(key, "HmacSHA256");
    }

    public String issueHumanToken(String userId, String email, String name) {
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .subject(userId)
                .claim("typ", TYPE_HUMAN)
                .claim("email", email)
                .claim("name", name)
                .jwtID(Ids.uuid())
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(12 * 3600)))
                .build();
        return sign(claims);
    }

    public String issueAgentToken(String agentId, String agentName, String workspaceId, String userId,
                                  String familyId, String intentId, String jti, Instant expiresAt) {
        return issueAgentToken(agentId, agentName, workspaceId, userId, familyId, intentId, jti, expiresAt, null);
    }

    /** When {@code dpopJkt} is set, the agent token is sender-constrained to that key thumbprint. */
    public String issueAgentToken(String agentId, String agentName, String workspaceId, String userId,
                                  String familyId, String intentId, String jti, Instant expiresAt, String dpopJkt) {
        Instant now = Instant.now();
        JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .subject(userId)
                .claim("typ", TYPE_AGENT)
                .claim("client_id", agentId)
                .claim("client_name", agentName)
                .claim("workspace_id", workspaceId)
                .claim("family_id", familyId)
                .claim("act", Map.of("sub", agentId, "name", agentName))
                .jwtID(jti)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(expiresAt));
        if (intentId != null) {
            builder.claim("intent_id", intentId);
        }
        if (dpopJkt != null && !dpopJkt.isBlank()) {
            // Named dpop_jkt rather than cnf.jkt: Spring Security 6.5's BearerTokenAuthenticationFilter
            // rejects cnf.jkt bearer tokens before our DPoP validation filter can run.
            builder.claim("dpop_jkt", dpopJkt);
        }
        return sign(builder.build());
    }

    public JWTClaimsSet parse(String token) {
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            if (!jwt.verify(verifier)) {
                throw ApiException.unauthorized("invalid_token", "Token signature is invalid.");
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            if (!ISSUER.equals(claims.getIssuer())) {
                throw ApiException.unauthorized("invalid_token", "Token issuer is invalid.");
            }
            Date exp = claims.getExpirationTime();
            if (exp == null || exp.toInstant().isBefore(Instant.now())) {
                throw ApiException.unauthorized("token_expired", "Token has expired.");
            }
            return claims;
        } catch (ParseException | JOSEException e) {
            throw ApiException.unauthorized("invalid_token", "Token is malformed or invalid.");
        }
    }

    private String sign(JWTClaimsSet claims) {
        try {
            SignedJWT jwt = new SignedJWT(
                    new JWSHeader.Builder(JWSAlgorithm.HS256).type(com.nimbusds.jose.JOSEObjectType.JWT).build(),
                    claims);
            jwt.sign(signer);
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException("Could not sign token", e);
        }
    }

    public static byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
