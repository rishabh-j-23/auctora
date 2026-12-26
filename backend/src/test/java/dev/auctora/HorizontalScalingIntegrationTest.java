package dev.auctora;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.auctora.service.EventBus;
import dev.auctora.service.MockSaasService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class HorizontalScalingIntegrationTest {
    @Autowired
    @Qualifier("bootstrapJdbcClient")
    private JdbcClient jdbc;

    @Autowired
    @Qualifier("bootstrapTransactionManager")
    private PlatformTransactionManager txManager;

    @Autowired
    private ObjectMapper mapper;

    @Test
    void eventsAndMockSaasStateAreSharedAcrossInstancesAndTenants() throws Exception {
        String wsA = UUID.randomUUID().toString();
        String wsB = UUID.randomUUID().toString();

        // Two independent EventBus instances (simulating two replicas) share the DB event log.
        EventBus replicaA = new EventBus(jdbc, mapper);
        EventBus replicaB = new EventBus(jdbc, mapper);
        SseEmitter emitter = replicaA.subscribe(wsA);
        replicaB.publish(wsA, "approval.updated", Map.of("approvalId", "ap-1"));
        replicaB.publish(wsB, "approval.updated", Map.of("approvalId", "ap-other"));
        replicaA.poll();
        Long countA = jdbc.sql("SELECT COUNT(*) FROM workspace_events WHERE workspace_id = :ws")
                .param("ws", wsA).query(Long.class).single();
        Long countB = jdbc.sql("SELECT COUNT(*) FROM workspace_events WHERE workspace_id = :ws")
                .param("ws", wsB).query(Long.class).single();
        assertThat(countA).isEqualTo(1);
        assertThat(countB).isEqualTo(1);
        emitter.complete();

        // Two independent MockSaasService instances share PostgreSQL-backed demo state.
        MockSaasService serviceA = new MockSaasService(jdbc, mapper, txManager);
        MockSaasService serviceB = new MockSaasService(jdbc, mapper, txManager);
        serviceA.reset(wsA);
        serviceB.reset(wsB);
        Map<String, Object> args = Map.of("_workspace", wsA, "orderId", "1042",
                "amount", 20, "reason", "scale test");
        String billing = "demo_billing_" + "x".repeat(18);
        serviceA.issueRefund(args, billing);
        @SuppressWarnings("unchecked")
        Map<String, Object> orderFromB = (Map<String, Object>) serviceB.getOrder(Map.of("_workspace", wsA, "orderId", "1042")).get("order");
        assertThat(new java.math.BigDecimal(String.valueOf(orderFromB.get("refundableBalance"))))
                .isEqualByComparingTo("109.00");

        serviceB.reset(wsA);
        @SuppressWarnings("unchecked")
        Map<String, Object> orderFromA = (Map<String, Object>) serviceA.getOrder(Map.of("_workspace", wsA, "orderId", "1042")).get("order");
        assertThat(new java.math.BigDecimal(String.valueOf(orderFromA.get("refundableBalance"))))
                .isEqualByComparingTo("129.00");

        // Other tenant's state is untouched.
        @SuppressWarnings("unchecked")
        Map<String, Object> orderB = (Map<String, Object>) serviceB.getOrder(Map.of("_workspace", wsB, "orderId", "1042")).get("order");
        assertThat(new java.math.BigDecimal(String.valueOf(orderB.get("refundableBalance"))))
                .isEqualByComparingTo("129.00");
    }
}
