package ru.example.payment_service_practice.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * Конфигурация Kafka: объявление топика событий платежей.
 * Почему так: одна партиция при ключе paymentId сохраняет порядок событий одного платежа; масштабирование
 * достигается несколькими партициями только при переходе на ключ с номером партиции и отказе от строгого порядка.
 */
@Configuration
public class KafkaConfig {

    /**
     * Создаёт топик для событий платежей с одной партицией для сохранения порядка событий платежа.
     */
    @Bean
    public NewTopic paymentEventsTopic(AppProperties properties) {
        return TopicBuilder.name(properties.getOutbox().getTopic())
                .partitions(1)
                .replicas(1)
                .build();
    }
}
