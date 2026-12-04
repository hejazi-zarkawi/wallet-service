package com.wallet.service.application;

import java.util.regex.Pattern;

import com.wallet.service.application.WalletException.Reason;
import com.wallet.service.persistence.WalletAccount;
import com.wallet.service.persistence.WalletAccountRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class WalletService {
    private static final Pattern SURROUNDING_WHITESPACE = Pattern.compile(
            "^[\\s\\p{javaWhitespace}]+|[\\s\\p{javaWhitespace}]+$", Pattern.UNICODE_CHARACTER_CLASS);

    private final WalletAccountRepository accounts;

    public WalletService(WalletAccountRepository accounts) {
        this.accounts = accounts;
    }

    @Transactional
    public AccountDetails createAccount(String name) {
        String trimmedName = SURROUNDING_WHITESPACE.matcher(name).replaceAll("");
        WalletAccount account = accounts.save(new WalletAccount(trimmedName));
        return new AccountDetails(account.getId(), account.getName(), account.getBalancePaise());
    }

    @Transactional(readOnly = true)
    public AccountBalance getBalance(long accountId) {
        WalletAccount account = accounts.findById(accountId)
                .orElseThrow(() -> accountNotFound(accountId));
        return new AccountBalance(account.getId(), account.getBalancePaise());
    }

    @Transactional
    public AccountBalance deposit(long accountId, long amountPaise) {
        requirePositiveAmount(amountPaise);
        WalletAccount account = lockAccount(accountId);
        long balance = creditedBalance(account, amountPaise);
        account.updateBalance(balance);
        return new AccountBalance(accountId, balance);
    }

    @Transactional
    public TransferResult transfer(long fromAccountId, long toAccountId, long amountPaise) {
        requirePositiveAmount(amountPaise);
        if (fromAccountId == toAccountId) {
            throw new WalletException(Reason.SELF_TRANSFER, "Choose two different accounts for a transfer.");
        }

        // Both directions take the same two locks in the same order.
        long firstId = Math.min(fromAccountId, toAccountId);
        WalletAccount first = lockAccount(firstId);
        WalletAccount second = lockAccount(Math.max(fromAccountId, toAccountId));
        boolean sourceIsFirst = fromAccountId == firstId;
        WalletAccount source = sourceIsFirst ? first : second;
        WalletAccount destination = sourceIsFirst ? second : first;

        if (source.getBalancePaise() < amountPaise) {
            throw new WalletException(Reason.INSUFFICIENT_FUNDS, "The source account has insufficient funds.");
        }
        long sourceBalance = source.getBalancePaise() - amountPaise;
        long destinationBalance = creditedBalance(destination, amountPaise);

        source.updateBalance(sourceBalance);
        destination.updateBalance(destinationBalance);
        return new TransferResult(fromAccountId, toAccountId, amountPaise, sourceBalance, destinationBalance);
    }

    private WalletAccount lockAccount(long accountId) {
        return accounts.findByIdForUpdate(accountId).orElseThrow(() -> accountNotFound(accountId));
    }

    private static WalletException accountNotFound(long accountId) {
        return new WalletException(Reason.ACCOUNT_NOT_FOUND, "Account %d was not found.".formatted(accountId));
    }

    private static void requirePositiveAmount(long amountPaise) {
        if (amountPaise <= 0) {
            throw new WalletException(Reason.INVALID_REQUEST, "The amount must be positive.");
        }
    }

    private static long creditedBalance(WalletAccount account, long amountPaise) {
        try {
            return Math.addExact(account.getBalancePaise(), amountPaise);
        } catch (ArithmeticException exception) {
            throw new WalletException(Reason.BALANCE_LIMIT_EXCEEDED, "The credit would exceed the balance limit.");
        }
    }

    public record AccountDetails(long accountId, String name, long balancePaise) {
    }

    public record AccountBalance(long accountId, long balancePaise) {
    }

    public record TransferResult(long fromAccountId, long toAccountId, long amountPaise,
                                 long fromBalancePaise, long toBalancePaise) {
    }
}
