package com.wallet.service.application;

public class WalletException extends RuntimeException {
    public enum Reason {
        ACCOUNT_NOT_FOUND,
        INVALID_REQUEST,
        SELF_TRANSFER,
        INSUFFICIENT_FUNDS,
        BALANCE_LIMIT_EXCEEDED,
        IDEMPOTENCY_KEY_CONFLICT
    }

    private final Reason reason;

    public WalletException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
