package dev.ledger.reconciliation;

import java.math.BigDecimal;

public record Payment(String paymentId, String orderId, BigDecimal amount) {}
