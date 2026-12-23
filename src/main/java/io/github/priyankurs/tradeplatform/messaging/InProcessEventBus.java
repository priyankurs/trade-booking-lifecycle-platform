package io.github.priyankurs.tradeplatform.messaging;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Dispatches events directly to the consumers in this JVM. The default when Kafka is not configured. */
@Component
@ConditionalOnProperty(name = "platform.event-bus", havingValue = "in-process", matchIfMissing = true)
public class InProcessEventBus implements EventBus {

    private final EventDispatcher dispatcher;

    public InProcessEventBus(EventDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    @Override
    public void publish(PlatformEvent event) {
        dispatcher.dispatch(event);
    }
}
