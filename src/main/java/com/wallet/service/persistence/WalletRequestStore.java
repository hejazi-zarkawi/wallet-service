package com.wallet.service.persistence;

import java.util.Objects;
import java.util.Optional;
import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.SQLErrorCodeSQLExceptionTranslator;
import org.springframework.stereotype.Repository;

@Repository
public class WalletRequestStore {
    private final JdbcTemplate jdbc;

    public WalletRequestStore(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
        // Use Spring's vendor codes so H2 key lock timeouts map to CannotAcquireLockException.
        this.jdbc.setExceptionTranslator(new SQLErrorCodeSQLExceptionTranslator(dataSource));
    }

    public void claim(String key, Request request) {
        jdbc.update("""
                INSERT INTO wallet_request (request_key, operation, account_id, destination_account_id, amount_paise)
                VALUES (?, ?, ?, ?, ?)
                """, key, request.operation().name(), request.accountId(), request.destinationAccountId(),
                request.amountPaise());
    }

    public void complete(String key, Balances balances) {
        int updated = jdbc.update("""
                UPDATE wallet_request
                SET account_balance_paise = ?, destination_balance_paise = ?
                WHERE request_key = ?
                """, balances.accountBalancePaise(), balances.destinationBalancePaise(), key);
        if (updated != 1) {
            throw new IllegalStateException("The wallet request claim could not be completed.");
        }
    }

    public Optional<Receipt> find(String key) {
        return jdbc.query("""
                SELECT operation, account_id, destination_account_id, amount_paise,
                       account_balance_paise, destination_balance_paise
                FROM wallet_request
                WHERE request_key = ?
                """, (row, index) -> {
                    Request request = new Request(Operation.valueOf(row.getString("operation")),
                            row.getLong("account_id"), row.getObject("destination_account_id", Long.class),
                            row.getLong("amount_paise"));
                    Balances balances = new Balances(
                            Objects.requireNonNull(row.getObject("account_balance_paise", Long.class)),
                            row.getObject("destination_balance_paise", Long.class));
                    return new Receipt(request, balances);
                }, key).stream().findFirst();
    }

    public enum Operation {
        DEPOSIT,
        TRANSFER
    }

    public record Request(Operation operation, long accountId, @Nullable Long destinationAccountId, long amountPaise) {
    }

    public record Balances(long accountBalancePaise, @Nullable Long destinationBalancePaise) {
    }

    public record Receipt(Request request, Balances balances) {
    }
}
