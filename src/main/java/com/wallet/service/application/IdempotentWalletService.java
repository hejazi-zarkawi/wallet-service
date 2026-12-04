package com.wallet.service.application;

import java.util.Objects;
import java.util.function.Supplier;

import com.wallet.service.application.WalletException.Reason;
import com.wallet.service.application.WalletService.AccountBalance;
import com.wallet.service.application.WalletService.TransferResult;
import com.wallet.service.persistence.WalletRequestStore;
import com.wallet.service.persistence.WalletRequestStore.Balances;
import com.wallet.service.persistence.WalletRequestStore.Operation;
import com.wallet.service.persistence.WalletRequestStore.Receipt;
import com.wallet.service.persistence.WalletRequestStore.Request;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class IdempotentWalletService {
    private final WalletService wallet;
    private final WalletRequestStore requests;
    private final TransactionTemplate transaction;

    public IdempotentWalletService(WalletService wallet, WalletRequestStore requests,
                                   PlatformTransactionManager transactionManager) {
        this.wallet = wallet;
        this.requests = requests;
        this.transaction = new TransactionTemplate(transactionManager);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public AccountBalance deposit(@Nullable String key, long accountId, long amountPaise) {
        if (key == null) {
            return wallet.deposit(accountId, amountPaise);
        }
        Request request = new Request(Operation.DEPOSIT, accountId, null, amountPaise);
        Balances balances = execute(key, request,
                () -> new Balances(wallet.deposit(accountId, amountPaise).balancePaise(), null));
        return new AccountBalance(accountId, balances.accountBalancePaise());
    }

    public TransferResult transfer(@Nullable String key, long fromAccountId, long toAccountId, long amountPaise) {
        if (key == null) {
            return wallet.transfer(fromAccountId, toAccountId, amountPaise);
        }
        Request request = new Request(Operation.TRANSFER, fromAccountId, toAccountId, amountPaise);
        Balances balances = execute(key, request, () -> {
            TransferResult result = wallet.transfer(fromAccountId, toAccountId, amountPaise);
            return new Balances(result.fromBalancePaise(), result.toBalancePaise());
        });
        return new TransferResult(fromAccountId, toAccountId, amountPaise, balances.accountBalancePaise(),
                Objects.requireNonNull(balances.destinationBalancePaise()));
    }

    private Balances execute(String key, Request request, Supplier<Balances> operation) {
        try {
            return Objects.requireNonNull(transaction.execute(status -> {
                try {
                    requests.claim(key, request);
                } catch (DuplicateKeyException exception) {
                    throw new KeyAlreadyClaimed(exception);
                }
                Balances balances = operation.get();
                requests.complete(key, balances);
                return balances;
            }));
        } catch (KeyAlreadyClaimed exception) {
            // The insert transaction has rolled back. Read the winning receipt in a fresh transaction.
            Receipt receipt = Objects.requireNonNull(transaction.execute(status -> requests.find(key).orElseThrow()));
            if (!receipt.request().equals(request)) {
                throw new WalletException(Reason.IDEMPOTENCY_KEY_CONFLICT,
                        "The idempotency key was already used for a different wallet request.");
            }
            return receipt.balances();
        }
    }

    private static class KeyAlreadyClaimed extends RuntimeException {
        KeyAlreadyClaimed(DuplicateKeyException cause) {
            super(cause);
        }
    }
}
