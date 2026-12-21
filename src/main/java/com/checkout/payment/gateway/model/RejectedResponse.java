package com.checkout.payment.gateway.model;

import java.util.List;

public record RejectedResponse(String status, List<String> errors) {
}
