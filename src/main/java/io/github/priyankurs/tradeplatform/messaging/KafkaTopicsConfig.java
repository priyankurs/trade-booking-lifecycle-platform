package io.github.priyankurs.tradeplatform.messaging;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
@ConditionalOnProperty(name = "platform.event-bus", havingValue = "kafka")
public class KafkaTopicsConfig {

    @Bean
    NewTopic tradeEvents() {
        return TopicBuilder.name(Topics.TRADE_EVENTS).partitions(6).replicas(1).build();
    }

    @Bean
    NewTopic cashflowEvents() {
        return TopicBuilder.name(Topics.CASHFLOW_EVENTS).partitions(6).replicas(1).build();
    }
}
