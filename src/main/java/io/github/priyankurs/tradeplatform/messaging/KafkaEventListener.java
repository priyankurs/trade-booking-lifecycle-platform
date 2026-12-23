package io.github.priyankurs.tradeplatform.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Consumes both topics and hands each event to the dispatcher. The dispatcher never throws (failures are retried
 * and then parked), so offsets always advance and one poisoned message cannot block a partition.
 */
@Component
@ConditionalOnProperty(name = "platform.event-bus", havingValue = "kafka")
public class KafkaEventListener {

    private final EventDispatcher dispatcher;
    private final ObjectMapper json;

    public KafkaEventListener(EventDispatcher dispatcher, ObjectMapper json) {
        this.dispatcher = dispatcher;
        this.json = json;
    }

    @KafkaListener(topics = {Topics.TRADE_EVENTS, Topics.CASHFLOW_EVENTS}, groupId = "${platform.kafka.group-id:trade-platform}")
    public void onMessage(String payload) throws JsonProcessingException {
        dispatcher.dispatch(json.readValue(payload, PlatformEvent.class));
    }
}
