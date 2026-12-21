package com.checkout.payment.gateway.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.checkout.payment.gateway.client.BankClient;
import com.checkout.payment.gateway.client.BankPaymentRequest;
import com.checkout.payment.gateway.client.BankPaymentResponse;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.PaymentNotFoundException;
import com.checkout.payment.gateway.exception.PaymentValidationException;
import com.checkout.payment.gateway.model.Payment;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import com.checkout.payment.gateway.validation.PaymentRequestValidator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class PaymentGatewayServiceTest {

  @Mock
  private PaymentsRepository paymentsRepository;
  @Mock
  private BankClient bankClient;

  @Test
  void savesAuthorizedPaymentWithOnlyLastFourDigits() {
    PaymentGatewayService service = service();
    when(bankClient.authorize(any(BankPaymentRequest.class)))
        .thenReturn(new BankPaymentResponse(true, "auth-code"));

    PostPaymentResponse response = service.processPayment(validRequest());

    ArgumentCaptor<Payment> paymentCaptor = ArgumentCaptor.forClass(Payment.class);
    verify(paymentsRepository).add(paymentCaptor.capture());
    Payment stored = paymentCaptor.getValue();
    assertEquals(PaymentStatus.AUTHORIZED, stored.status());
    assertEquals("auth-code", stored.authorizationCode());
    assertEquals("8877", stored.cardNumberLastFour());
    assertEquals("8877", response.cardNumberLastFour());
    assertEquals("Authorized", response.status().getName());
  }

  @Test
  void savesDeclinedPayment() {
    PaymentGatewayService service = service();
    when(bankClient.authorize(any(BankPaymentRequest.class)))
        .thenReturn(new BankPaymentResponse(false, ""));

    PostPaymentResponse response = service.processPayment(validRequest());

    assertEquals(PaymentStatus.DECLINED, response.status());
    verify(paymentsRepository).add(any(Payment.class));
  }

  @Test
  void rejectsInvalidRequestBeforeCallingBank() {
    PaymentGatewayService service = service();
    PostPaymentRequest request = validRequest();
    request.setAmount(0);

    assertThrows(PaymentValidationException.class, () -> service.processPayment(request));

    verify(bankClient, never()).authorize(any());
    verify(paymentsRepository, never()).add(any());
  }

  @Test
  void retrievesStoredPayment() {
    UUID id = UUID.randomUUID();
    Payment payment = new Payment(id, PaymentStatus.AUTHORIZED, "auth-code", "8877",
        4, 2027, "GBP", 100);
    when(paymentsRepository.get(id)).thenReturn(Optional.of(payment));

    var response = service().getPaymentById(id);

    assertEquals(id, response.id());
    assertEquals(PaymentStatus.AUTHORIZED, response.status());
    assertEquals("8877", response.cardNumberLastFour());
    assertEquals(100, response.amount());
  }

  @Test
  void throwsWhenPaymentDoesNotExist() {
    UUID id = UUID.randomUUID();
    when(paymentsRepository.get(id)).thenReturn(Optional.empty());

    assertThrows(PaymentNotFoundException.class, () -> service().getPaymentById(id));
  }

  private PaymentGatewayService service() {
    PaymentRequestValidator validator = new PaymentRequestValidator(
        Clock.fixed(Instant.parse("2025-01-15T00:00:00Z"), ZoneOffset.UTC));
    return new PaymentGatewayService(paymentsRepository, validator, bankClient);
  }

  private PostPaymentRequest validRequest() {
    PostPaymentRequest request = new PostPaymentRequest();
    request.setCardNumber("2222405343248877");
    request.setExpiryMonth(4);
    request.setExpiryYear(2027);
    request.setCurrency("GBP");
    request.setAmount(100);
    request.setCvv("012");
    return request;
  }
}
