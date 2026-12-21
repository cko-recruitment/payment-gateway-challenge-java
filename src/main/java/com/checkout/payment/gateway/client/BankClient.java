package com.checkout.payment.gateway.client;

import com.checkout.payment.gateway.exception.BankUnavailableException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

@Component
public class BankClient {

  private final RestTemplate restTemplate;
  private final String paymentsUrl;

  public BankClient(RestTemplate restTemplate, @Value("${bank.base-url}") String bankBaseUrl) {
    this.restTemplate = restTemplate;
    this.paymentsUrl = bankBaseUrl.replaceAll("/+$", "") + "/payments";
  }

  public BankPaymentResponse authorize(BankPaymentRequest request) {
    final BankPaymentResponse response;
    try {
      response = restTemplate.postForObject(paymentsUrl, request, BankPaymentResponse.class);
    } catch (RestClientException ex) {
      throw new BankUnavailableException("The acquiring bank could not process the payment", ex);
    }

    if (response == null || response.authorized() == null) {
      throw new BankUnavailableException("The acquiring bank returned an invalid response");
    }
    return response;
  }
}
