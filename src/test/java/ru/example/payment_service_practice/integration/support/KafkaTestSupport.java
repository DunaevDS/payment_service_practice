package ru.example.payment_service_practice.integration.support;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Вспомогательный Kafka-консьюмер для интеграционных тестов: читает события конкретного платежа.
 */
public final class KafkaTestSupport {

    /** Утилитарный класс: запрещает создание экземпляров. */
    private KafkaTestSupport() {
    }

    /**
     * Читает события платежа из Kafka до появления всех ожидаемых типов или истечения таймаута.
     * Уникальная группа и auto.offset.reset=earliest позволяют видеть события, опубликованные до старта чтения.
     */
    public static List<JsonNode> awaitPaymentEvents(String bootstrapServers, UUID paymentId,
            Set<String> expectedTypes, Duration timeout) throws Exception {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "test-" + paymentId + "-" + UUID.randomUUID());
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");

        ObjectMapper mapper = new ObjectMapper();
        Map<String, JsonNode> foundByEventId = new LinkedHashMap<>();
        long deadline = System.nanoTime() + timeout.toNanos();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props)) {
            consumer.subscribe(List.of(AbstractIntegrationTest.KAFKA_TOPIC));
            while (System.nanoTime() < deadline) {
                ConsumerRecords<String, String> records = consumer.poll(Duration.ofMillis(200));
                for (ConsumerRecord<String, String> record : records) {
                    if (!paymentId.toString().equals(record.key())) {
                        continue;
                    }
                    JsonNode event = mapper.readTree(record.value());
                    foundByEventId.putIfAbsent(event.get("eventId").asText(), event);
                }
                Set<String> types = foundByEventId.values().stream()
                        .map(node -> node.get("eventType").asText())
                        .collect(Collectors.toSet());
                if (types.containsAll(expectedTypes)) {
                    break;
                }
            }
        }
        return new ArrayList<>(foundByEventId.values());
    }
}
