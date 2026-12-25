package dev.auctora.common;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.nio.charset.StandardCharsets;

/**
 * Deterministic JSON rendering used for action hashing and hashing credentials. Keys are sorted at
 * every level so semantically equal argument objects produce the same bytes.
 */
public final class CanonicalJson {
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);

    private CanonicalJson() {
    }

    public static String of(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not canonicalize JSON", e);
        }
    }

    public static String sha256Hex(String input) {
        return java.util.HexFormat.of().formatHex(
                dev.auctora.service.CryptoService.sha256(input.getBytes(StandardCharsets.UTF_8)));
    }

    public static String actionHash(String workspaceId, String agentId, String toolId, String toolName,
                                    Object args, String policyId, int policyVersion, String tokenJti) {
        java.util.Map<String, Object> envelope = new java.util.LinkedHashMap<>();
        envelope.put("workspaceId", workspaceId);
        envelope.put("agentId", agentId);
        envelope.put("toolId", toolId);
        envelope.put("tool", toolName);
        envelope.put("arguments", args);
        envelope.put("policyId", policyId);
        envelope.put("policyVersion", policyVersion);
        envelope.put("tokenJti", tokenJti);
        return sha256Hex(of(envelope));
    }
}
