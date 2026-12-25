package dev.incidentagent.demo.api.payment;

/** The payment provider didn't answer, or declined. */
public class PaymentException extends RuntimeException {
    public PaymentException(String message) {
        super(message);
    }
}
