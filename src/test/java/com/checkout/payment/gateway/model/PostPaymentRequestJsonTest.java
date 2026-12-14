package com.checkout.payment.gateway.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.checkout.payment.gateway.configuration.JacksonConfiguration;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Arrays;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.json.JsonTest;
import org.springframework.context.annotation.Import;

@JsonTest
@Import(JacksonConfiguration.class)
class PostPaymentRequestJsonTest {

  private static final String VALID_JSON = """
      {
        "card_number": "0000000000000001",
        "expiry_month": 7,
        "expiry_year": 2026,
        "currency": "GBP",
        "amount": 9223372036854775807,
        "cvv": "012"
      }
      """;

  @Autowired
  private ObjectMapper objectMapper;

  @Test
  void readsTheSnakeCaseContractWithoutLosingDigitsOrIntegerPrecision()
      throws JsonProcessingException {
    PostPaymentRequest request = objectMapper.readValue(VALID_JSON, PostPaymentRequest.class);

    assertThat(request).isEqualTo(new PostPaymentRequest("0000000000000001", 7, 2026, "GBP",
        Long.MAX_VALUE, "012"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"{}", """
          {"card_number": null, "expiry_month": null, "expiry_year": null,
           "currency": null, "amount": null, "cvv": null}
          """})
  void leavesMissingAndNullFieldsForRequiredFieldValidation(String json)
      throws JsonProcessingException {
    assertThat(objectMapper.readValue(json, PostPaymentRequest.class))
        .isEqualTo(new PostPaymentRequest(null, null, null, null, null, null));
  }

  @ParameterizedTest(name = "{0} rejects {1}")
  @MethodSource("invalidTypedFields")
  void rejectsCoercionAndNonScalarValues(String field, String value)
      throws JsonProcessingException {
    ObjectNode json = (ObjectNode) objectMapper.readTree(VALID_JSON);
    json.set(field, objectMapper.readTree(value));

    assertThatThrownBy(() -> objectMapper.readValue(json.toString(), PostPaymentRequest.class))
        .isInstanceOf(JsonProcessingException.class);
  }

  static Stream<Arguments> invalidTypedFields() {
    Stream<Arguments> strings = Arrays.stream(new String[]{"card_number", "currency", "cvv"})
        .flatMap(field -> Stream.of("123", "1.5", "true", "{}", "[]")
            .map(value -> Arguments.of(field, value)));
    Stream<Arguments> integers =
        Arrays.stream(new String[]{"expiry_month", "expiry_year", "amount"})
            .flatMap(field -> Stream.of(
                    "\"100\"", "\"\"", "\" \"", "1.0", "1.5", "1e2", "true", "{}", "[]")
                .map(value -> Arguments.of(field, value)));
    return Stream.concat(strings, integers);
  }

  @ParameterizedTest
  @CsvSource({"expiry_month, 2147483648", "expiry_month, -2147483649",
      "expiry_year, 2147483648", "expiry_year, -2147483649",
      "amount, 9223372036854775808", "amount, -9223372036854775809"})
  void rejectsOverflowInsteadOfTruncating(String field, String value)
      throws JsonProcessingException {
    ObjectNode json = (ObjectNode) objectMapper.readTree(VALID_JSON);
    json.set(field, objectMapper.readTree(value));

    assertThatThrownBy(() -> objectMapper.readValue(json.toString(), PostPaymentRequest.class))
        .isInstanceOf(JsonProcessingException.class);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "{", "{\"card_number\":", "[]"})
  void rejectsMalformedOrNonObjectRequests(String json) {
    assertThatThrownBy(() -> objectMapper.readValue(json, PostPaymentRequest.class))
        .isInstanceOf(JsonProcessingException.class);
  }

  @ParameterizedTest
  @ValueSource(strings = {"{}", "[]", "true", "null", "1", "\"extra\"", "garbage"})
  void rejectsContentAfterThePaymentObject(String suffix) {
    assertThatThrownBy(() -> objectMapper.readValue(VALID_JSON + suffix, PostPaymentRequest.class))
        .isInstanceOf(JsonProcessingException.class);
  }

  @ParameterizedTest
  @ValueSource(strings = {"\n", "\r\n", "\t", " \r\n\t"})
  void acceptsTrailingJsonWhitespace(String suffix) throws JsonProcessingException {
    assertThat(objectMapper.readValue(VALID_JSON + suffix, PostPaymentRequest.class))
        .isEqualTo(new PostPaymentRequest("0000000000000001", 7, 2026, "GBP", Long.MAX_VALUE,
            "012"));
  }
}