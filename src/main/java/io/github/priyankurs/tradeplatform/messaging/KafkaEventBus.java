package io.github.priyankurs.tradeplatform.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Publishes to Kafka, keyed by trade id, and waits for the broker ack before the outbox row is marked. */
@Component
@ConditionalOnProperty(name = "platform.event-bus", havingValue = "kafka")
public class KafkaEventBus implements EventBus {

    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper json;

    public KafkaEventBus(KafkaTemplate<String, String> kafka, ObjectMapper json) {
        this.kafka = kafka;
        this.json = json;
    }

    @Override
    public void publish(PlatformEvent event) {
        try {
            kafka.send(event.eventType().topic(), Long.toString(event.tradeId()), json.writeValueAsString(event))
                    .get(10, TimeUnit.SECONDS);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialise " + event, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted publishing " + event.eventId(), e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("Kafka did not acknowledge " + event.eventId(), e);
        }
    }
}
