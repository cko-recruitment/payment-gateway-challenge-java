package com.checkout.payment.gateway.service;

import com.checkout.payment.gateway.client.BankClient;
import com.checkout.payment.gateway.client.BankPaymentRequest;
import com.checkout.payment.gateway.client.BankPaymentResponse;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.PaymentNotFoundException;
import com.checkout.payment.gateway.model.GetPaymentResponse;
import com.checkout.payment.gateway.model.Payment;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import com.checkout.payment.gateway.validation.PaymentRequestValidator;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class PaymentGatewayService {

  private final PaymentsRepository paymentsRepository;
  private final PaymentRequestValidator requestValidator;
  private final BankClient bankClient;

  public PaymentGatewayService(
      PaymentsRepository paymentsRepository,
      PaymentRequestValidator requestValidator,
      BankClient bankClient) {
    this.paymentsRepository = paymentsRepository;
    this.requestValidator = requestValidator;
    this.bankClient = bankClient;
  }

  public GetPaymentResponse getPaymentById(UUID id) {
    Payment payment = paymentsRepository.get(id).orElseThrow(PaymentNotFoundException::new);
    return new GetPaymentResponse(
        payment.id(),
        payment.status(),
        payment.cardNumberLastFour(),
        payment.expiryMonth(),
        payment.expiryYear(),
        payment.currency(),
        payment.amount());
  }

  public PostPaymentResponse processPayment(PostPaymentRequest paymentRequest) {
    requestValidator.validate(paymentRequest);

    BankPaymentRequest bankRequest = new BankPaymentRequest(
        paymentRequest.getCardNumber(),
        paymentRequest.getExpiryDate(),
        paymentRequest.getCurrency(),
        paymentRequest.getAmount(),
        paymentRequest.getCvv());
    BankPaymentResponse bankResponse = bankClient.authorize(bankRequest);

    Payment payment = new Payment(
        UUID.randomUUID(),
        bankResponse.authorized()
            ? PaymentStatus.AUTHORIZED
            : PaymentStatus.DECLINED,
        bankResponse.authorizationCode(),
        paymentRequest.getCardNumber().substring(paymentRequest.getCardNumber().length() - 4),
        paymentRequest.getExpiryMonth(),
        paymentRequest.getExpiryYear(),
        paymentRequest.getCurrency(),
        paymentRequest.getAmount());
    paymentsRepository.add(payment);

    return new PostPaymentResponse(
        payment.id(),
        payment.status(),
        payment.cardNumberLastFour(),
        payment.expiryMonth(),
        payment.expiryYear(),
        payment.currency(),
        payment.amount());
  }
}
