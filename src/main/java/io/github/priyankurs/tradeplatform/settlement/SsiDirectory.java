package io.github.priyankurs.tradeplatform.settlement;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Standard settlement instructions per counterparty. Seeded from configuration
 * ({@code platform.settlement.ssi.<counterparty>=<account ref>}) and maintainable through the ops API. A missing SSI
 * makes settlement generation fail, which is exactly the failure the dead-letter flow is designed for.
 */
@Component
@ConfigurationProperties("platform.settlement")
public class SsiDirectory {

    private final Map<String, String> ssi = new ConcurrentHashMap<>();

    public Map<String, String> getSsi() {
        return ssi;
    }

    public Optional<String> accountFor(String counterparty) {
        return Optional.ofNullable(ssi.get(counterparty));
    }

    public void register(String counterparty, String accountRef) {
        ssi.put(counterparty, accountRef);
    }
}
