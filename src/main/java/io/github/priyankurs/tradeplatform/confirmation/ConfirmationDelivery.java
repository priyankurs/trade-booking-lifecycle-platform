package io.github.priyankurs.tradeplatform.confirmation;

import com.fasterxml.jackson.databind.JsonNode;

/** Hands a generated confirmation to a delivery channel (SFTP, email, client portal). Returns a delivery reference. */
public interface ConfirmationDelivery {

    String deliver(long confirmationId, String counterparty, JsonNode document);
}
