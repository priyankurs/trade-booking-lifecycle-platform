package io.github.priyankurs.tradeplatform;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class TradePlatformApplication {

    public static void main(String[] args) {
        SpringApplication.run(TradePlatformApplication.class, args);
    }
}
