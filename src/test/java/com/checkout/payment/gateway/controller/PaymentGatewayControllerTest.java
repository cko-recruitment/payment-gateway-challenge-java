package com.checkout.payment.gateway.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.BankUnavailableException;
import com.checkout.payment.gateway.exception.PaymentNotFoundException;
import com.checkout.payment.gateway.exception.PaymentValidationException;
import com.checkout.payment.gateway.model.GetPaymentResponse;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import com.checkout.payment.gateway.service.PaymentGatewayService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class PaymentGatewayControllerTest {

  @Autowired
  private MockMvc mvc;

  @MockBean
  private PaymentGatewayService paymentGatewayService;

  @Test
  void postPaymentReturnsCreatedResponseAndLocation() throws Exception {
    UUID id = UUID.randomUUID();
    when(paymentGatewayService.processPayment(any())).thenReturn(
        new PostPaymentResponse(id, PaymentStatus.AUTHORIZED, "8877", 4, 2027, "GBP", 100));

    mvc.perform(post("/payments")
            .contentType("application/json")
            .content(validRequest()))
        .andExpect(status().isCreated())
        .andExpect(header().string("Location", "/payments/" + id))
        .andExpect(jsonPath("$.id").value(id.toString()))
        .andExpect(jsonPath("$.status").value("Authorized"))
        .andExpect(jsonPath("$.cardNumberLastFour").value("8877"))
        .andExpect(jsonPath("$.cvv").doesNotExist())
        .andExpect(jsonPath("$.cardNumber").doesNotExist());
  }

  @Test
  void invalidPaymentReturnsRejectedResponse() throws Exception {
    when(paymentGatewayService.processPayment(any()))
        .thenThrow(new PaymentValidationException(List.of("amount: must be greater than zero")));

    mvc.perform(post("/payments")
            .contentType("application/json")
            .content(validRequest()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.status").value("Rejected"))
        .andExpect(jsonPath("$.errors[0]").value("amount: must be greater than zero"));
  }

  @Test
  void malformedJsonReturnsRejectedResponse() throws Exception {
    mvc.perform(post("/payments").contentType("application/json").content("{"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.status").value("Rejected"))
        .andExpect(jsonPath("$.errors[0]").value("request: is invalid"));
  }

  @Test
  void decimalAmountIsNotCoercedToInteger() throws Exception {
    mvc.perform(post("/payments")
            .contentType("application/json")
            .content(validRequest().replace("\"amount\": 100", "\"amount\": 10.5")))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.status").value("Rejected"));
  }

  @Test
  void bankFailureReturnsBadGateway() throws Exception {
    when(paymentGatewayService.processPayment(any()))
        .thenThrow(new BankUnavailableException("Bank unavailable"));

    mvc.perform(post("/payments")
            .contentType("application/json")
            .content(validRequest()))
        .andExpect(status().isBadGateway())
        .andExpect(jsonPath("$.message").value("Payment processor unavailable"));
  }

  @Test
  void existingPaymentCanBeRetrieved() throws Exception {
    UUID id = UUID.randomUUID();
    when(paymentGatewayService.getPaymentById(id)).thenReturn(
        new GetPaymentResponse(id, PaymentStatus.DECLINED, "8877", 4, 2027, "GBP", 100));

    mvc.perform(get("/payments/" + id))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("Declined"))
        .andExpect(jsonPath("$.cardNumberLastFour").value("8877"))
        .andExpect(jsonPath("$.cvv").doesNotExist());
  }

  @Test
  void unknownPaymentReturnsNotFound() throws Exception {
    UUID id = UUID.randomUUID();
    when(paymentGatewayService.getPaymentById(id)).thenThrow(new PaymentNotFoundException());

    mvc.perform(get("/payments/" + id))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.message").value("Page not found"));
  }

  @Test
  void malformedPaymentIdReturnsRejectedResponse() throws Exception {
    mvc.perform(get("/payments/not-a-uuid"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.status").value("Rejected"));
  }

  private String validRequest() {
    return """
        {
          "card_number": "2222405343248877",
          "expiry_month": 4,
          "expiry_year": 2027,
          "currency": "GBP",
          "amount": 100,
          "cvv": "012"
        }
        """;
  }
}
