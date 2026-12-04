package com.hub.controlplane.infrastructure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import java.util.List;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.DescribeClusterResult;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.Node;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Status;

/** Kafka 探活测试，验证集群元数据而非仅验证 TCP 端口可连接。 */
class KafkaConnectivityConfigurationTest {

    /** 验证有实际 broker 元数据时集群可用。 */
    @Test
    void acceptsVisibleBroker() {
        var client = mock(AdminClient.class);
        var result = mock(DescribeClusterResult.class);
        when(client.describeCluster()).thenReturn(result);
        when(result.nodes())
                .thenReturn(KafkaFuture.completedFuture(List.of(new Node(1, "broker", 9092))));
        assertEquals(
                Status.UP,
                new KafkaConnectivityConfiguration()
                        .kafkaHealthIndicator(client)
                        .health()
                        .getStatus());
    }

    /** 验证空集群不被当作可用连接。 */
    @Test
    void rejectsClusterWithoutBrokers() {
        var client = mock(AdminClient.class);
        var result = mock(DescribeClusterResult.class);
        when(client.describeCluster()).thenReturn(result);
        when(result.nodes()).thenReturn(KafkaFuture.completedFuture(List.of()));
        assertEquals(
                Status.DOWN,
                new KafkaConnectivityConfiguration()
                        .kafkaHealthIndicator(client)
                        .health()
                        .getStatus());
    }

    /** 验证认证或元数据错误不会在健康详情中回显敏感内容。 */
    @Test
    void hidesRemoteErrorMessage() {
        var client = mock(AdminClient.class);
        when(client.describeCluster()).thenThrow(new IllegalStateException("fake-secret"));
        var health = new KafkaConnectivityConfiguration().kafkaHealthIndicator(client).health();
        assertEquals(Status.DOWN, health.getStatus());
        assertFalse(health.toString().contains("fake-secret"));
    }
}
