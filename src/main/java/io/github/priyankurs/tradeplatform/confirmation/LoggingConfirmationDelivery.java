package io.github.priyankurs.tradeplatform.confirmation;

import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Default channel: logs the hand-off. Replace with a real SFTP / email / portal adapter. */
@Component
public class LoggingConfirmationDelivery implements ConfirmationDelivery {

    private static final Logger log = LoggerFactory.getLogger(LoggingConfirmationDelivery.class);

    @Override
    public String deliver(long confirmationId, String counterparty, JsonNode document) {
        log.info("Delivering confirmation {} to {}", confirmationId, counterparty);
        return "log://confirmations/" + confirmationId;
    }
}
