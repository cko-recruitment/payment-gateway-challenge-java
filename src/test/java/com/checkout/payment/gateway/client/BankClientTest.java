package com.checkout.payment.gateway.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.checkout.payment.gateway.exception.BankUnavailableException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class BankClientTest {

  @Test
  void sendsExpectedBankRequestAndReadsAuthorization() {
    RestTemplate restTemplate = new RestTemplate();
    MockRestServiceServer server = MockRestServiceServer.createServer(restTemplate);
    BankClient bankClient = new BankClient(restTemplate, "http://localhost:8080/");
    BankPaymentRequest request = request();

    server.expect(requestTo("http://localhost:8080/payments"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(content().contentType(MediaType.APPLICATION_JSON))
        .andExpect(content().json("""
            {
              "card_number": "2222405343248877",
              "expiry_date": "04/2027",
              "currency": "GBP",
              "amount": 100,
              "cvv": "012"
            }
            """))
        .andRespond(withSuccess(
            "{\"authorized\":true,\"authorization_code\":\"auth-code\"}",
            MediaType.APPLICATION_JSON));

    BankPaymentResponse response = bankClient.authorize(request);

    assertTrue(response.authorized());
    assertEquals("auth-code", response.authorizationCode());
    server.verify();
  }

  @Test
  void translatesBankErrorsToUnavailableException() {
    RestTemplate restTemplate = new RestTemplate();
    MockRestServiceServer server = MockRestServiceServer.createServer(restTemplate);
    BankClient bankClient = new BankClient(restTemplate, "http://localhost:8080");
    server.expect(requestTo("http://localhost:8080/payments"))
        .andRespond(withServerError());

    assertThrows(BankUnavailableException.class, () -> bankClient.authorize(request()));
    server.verify();
  }

  @Test
  void returnsDeclinedResponse() {
    RestTemplate restTemplate = new RestTemplate();
    MockRestServiceServer server = MockRestServiceServer.createServer(restTemplate);
    BankClient bankClient = new BankClient(restTemplate, "http://localhost:8080");
    server.expect(requestTo("http://localhost:8080/payments"))
        .andRespond(withSuccess(
            "{\"authorized\":false,\"authorization_code\":\"\"}",
            MediaType.APPLICATION_JSON));

    BankPaymentResponse response = bankClient.authorize(request());

    assertFalse(response.authorized());
    assertEquals("", response.authorizationCode());
    server.verify();
  }

  @Test
  void rejectsEmptyBankResponse() {
    RestTemplate restTemplate = new RestTemplate();
    MockRestServiceServer server = MockRestServiceServer.createServer(restTemplate);
    BankClient bankClient = new BankClient(restTemplate, "http://localhost:8080");
    server.expect(requestTo("http://localhost:8080/payments"))
        .andRespond(withSuccess("", MediaType.APPLICATION_JSON));

    assertThrows(BankUnavailableException.class, () -> bankClient.authorize(request()));
    server.verify();
  }

  @Test
  void rejectsBankResponseWithoutAuthorizationOutcome() {
    RestTemplate restTemplate = new RestTemplate();
    MockRestServiceServer server = MockRestServiceServer.createServer(restTemplate);
    BankClient bankClient = new BankClient(restTemplate, "http://localhost:8080");
    server.expect(requestTo("http://localhost:8080/payments"))
        .andRespond(withSuccess("{\"authorization_code\":\"auth-code\"}", MediaType.APPLICATION_JSON));

    assertThrows(BankUnavailableException.class, () -> bankClient.authorize(request()));
    server.verify();
  }

  private BankPaymentRequest request() {
    return new BankPaymentRequest("2222405343248877", "04/2027", "GBP", 100, "012");
  }
}
