package com.server.config;

import tools.jackson.core.JsonParser;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JacksonModule;
import tools.jackson.databind.deser.jdk.NumberDeserializers;
import tools.jackson.databind.module.SimpleModule;
import com.server.exception.InvalidAmountException;
import com.server.util.Amounts;
import org.springframework.boot.jackson.autoconfigure.JsonFactoryBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.math.BigDecimal;

/**
 * How request bodies are read: Spring Boot registers every {@link JacksonModule} bean with the
 * JsonMapper behind {@code @RequestBody}, so this applies to every request DTO at once.
 */
@Configuration
public class JacksonConfig {

    @Bean
    public JacksonModule amountModule() {
        SimpleModule module = new SimpleModule("amounts");
        module.addDeserializer(BigDecimal.class, new AmountDeserializer());
        return module;
    }

    /**
     * What one JSON document may hold, so a body within its size (RequestBodyLimitFilter) still
     * can't cost much to read: 64 levels of nesting, strings of a million characters and numbers
     * of 100 digits, far above any real request, webhook or saved record. Past them: 400.
     */
    @Bean
    public JsonFactoryBuilderCustomizer readLimits() {
        return factory -> factory.streamReadConstraints(StreamReadConstraints.builder()
                .maxNestingDepth(64)
                .maxStringLength(1_000_000)
                .maxNumberLength(100)
                .build());
    }

    /**
     * Every BigDecimal in every request body (prices, payments, discounts) is refused with 400
     * "Enter a valid amount" unless it is within {@link Amounts#withinBounds}, before any
     * service does arithmetic with it.
     */
    static class AmountDeserializer extends NumberDeserializers.BigDecimalDeserializer {

        @Override
        public BigDecimal deserialize(JsonParser p, DeserializationContext ctxt) {
            BigDecimal value = super.deserialize(p, ctxt);
            if (value != null && !Amounts.withinBounds(value)) throw new InvalidAmountException(p);
            return value;
        }
    }
}
