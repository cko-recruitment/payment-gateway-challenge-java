package com.example.gateway.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Field;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Guards INV-1 at the domain-model level: {@link Payment} must be unable to hold raw card data.
 */
class DomainModelTest {

    @Test
    void paymentDoesNotExposeCardNumberOrCvv() {
        List<String> fieldNames = Arrays.stream(Payment.class.getDeclaredFields())
                .map(Field::getName)
                .toList();
        List<String> componentNames = Arrays.stream(Payment.class.getRecordComponents())
                .map(RecordComponent::getName)
                .toList();

        assertThat(fieldNames).doesNotContain("cardNumber", "cvv");
        assertThat(componentNames).doesNotContain("cardNumber", "cvv");
    }
}
