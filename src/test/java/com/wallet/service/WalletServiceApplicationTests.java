package com.wallet.service;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class WalletServiceApplicationTests {
    private static final String ACCOUNTS = "/api/v1/accounts";
    private static final String TRANSFERS = "/api/v1/transfers";
    private static final String BALANCE = ACCOUNTS + "/%d/balance";
    private static final String DEPOSITS = ACCOUNTS + "/%d/deposits";

    private final MockMvc mvc;
    private final JsonMapper json;
    private final DataSource dataSource;

    @Autowired
    WalletServiceApplicationTests(MockMvc mvc, JsonMapper json, DataSource dataSource) {
        this.mvc = mvc;
        this.json = json;
        this.dataSource = dataSource;
    }

    @Test
    void createsAnAccountAndDepositsMoney() throws Exception {
        long accountId = createAccount("Asha");
        assertBalance(accountId, 0);

        deposit(accountId, 500)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountId").value(accountId))
                .andExpect(jsonPath("$.balancePaise").value(500));
        assertBalance(accountId, 500);
    }

    @Test
    void transfersFromTheHigherIdAndReturnsBothBalances() throws Exception {
        long destination = createAccount("Destination");
        long source = createAccount("Source");
        assertThat(source).isGreaterThan(destination);
        deposit(source, 700).andExpect(status().isOk());
        deposit(destination, 50).andExpect(status().isOk());

        transfer(source, destination, 250)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fromAccountId").value(source))
                .andExpect(jsonPath("$.toAccountId").value(destination))
                .andExpect(jsonPath("$.amountPaise").value(250))
                .andExpect(jsonPath("$.fromBalancePaise").value(450))
                .andExpect(jsonPath("$.toBalancePaise").value(300));
        assertBalance(source, 450);
        assertBalance(destination, 300);
    }

    @Test
    void refusesAnOverdraftWithoutChangingEitherAccount() throws Exception {
        long source = createAccount("Source");
        long destination = createAccount("Destination");
        deposit(source, 100).andExpect(status().isOk());
        deposit(destination, 50).andExpect(status().isOk());

        transfer(source, destination, 101)
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_FUNDS"));
        assertBalance(source, 100);
        assertBalance(destination, 50);
    }

    @Test
    void transfersTheExactBalanceEvenAtLongMaxValue() throws Exception {
        long source = createAccount("Source");
        long destination = createAccount("Destination");
        deposit(source, Long.MAX_VALUE).andExpect(status().isOk());

        transfer(source, destination, Long.MAX_VALUE)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fromBalancePaise").value(0))
                .andExpect(jsonPath("$.toBalancePaise").value(Long.MAX_VALUE));
        assertBalance(source, 0);
        assertBalance(destination, Long.MAX_VALUE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"amountPaise\":null}", "{\"amountPaise\":0}", "{\"amountPaise\":-1}",
            "{\"amountPaise\":1.5}", "{\"amountPaise\":1.0}", "{\"amountPaise\":\"1\"}",
            "{\"amountPaise\":9223372036854775808}"})
    void rejectsInvalidDepositAmounts(String body) throws Exception {
        long accountId = createAccount("Account");

        postJson(DEPOSITS.formatted(accountId), body)
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        assertBalance(accountId, 0);
    }

    @Test
    void rejectsAnInvalidAccountNameAndPathId() throws Exception {
        postJson(ACCOUNTS, "{\"name\":\"  \"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("name"));
        postJson(ACCOUNTS, "{\"name\":\"\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("name"));
        postJson(ACCOUNTS, "{\"name\":\"\\u00a0\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("name"));
        postJson(ACCOUNTS, "{\"name\":42}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        postJson(ACCOUNTS, "{\"name\":\"%s\"}".formatted("n".repeat(101)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("name"));
        mvc.perform(get(BALANCE.formatted(0)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void trimsUnicodeWhitespaceAroundAValidName() throws Exception {
        postJson(ACCOUNTS, "{\"name\":\" \\u00a0Ada\\u2003 \"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("Ada"));
    }

    @Test
    void refusesASelfTransferWithoutChangingTheAccount() throws Exception {
        long accountId = createAccount("Account");
        deposit(accountId, 100).andExpect(status().isOk());

        transfer(accountId, accountId, 20)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("SELF_TRANSFER"));
        assertBalance(accountId, 100);
    }

    @Test
    void refusesAnOverflowingTransferWithoutDebitingTheSource() throws Exception {
        long source = createAccount("Source");
        long destination = createAccount("Destination");
        deposit(source, 100).andExpect(status().isOk());
        deposit(destination, Long.MAX_VALUE).andExpect(status().isOk());

        transfer(source, destination, 1)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BALANCE_LIMIT_EXCEEDED"));
        assertBalance(source, 100);
        assertBalance(destination, Long.MAX_VALUE);
    }

    @Test
    void refusesAnOverflowingDepositWithoutChangingTheBalance() throws Exception {
        long accountId = createAccount("Account");
        deposit(accountId, Long.MAX_VALUE).andExpect(status().isOk());

        deposit(accountId, 1)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BALANCE_LIMIT_EXCEEDED"));
        assertBalance(accountId, Long.MAX_VALUE);
    }

    @Test
    void returnsNotFoundForAMissingAccountAndLeavesTheSourceUnchanged() throws Exception {
        long source = createAccount("Source");
        deposit(source, 100).andExpect(status().isOk());
        long missingId = Long.MAX_VALUE;

        mvc.perform(get(BALANCE.formatted(missingId)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
        deposit(missingId, 10).andExpect(status().isNotFound());
        transfer(source, missingId, 20)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
        transfer(missingId, source, 20).andExpect(status().isNotFound());
        assertBalance(source, 100);
    }

    @Test
    void returnsARetryableResponseWhenAnAccountLockTimesOut() throws Exception {
        long accountId = createAccount("Account");

        // The API uses a separate transaction while this connection holds the row lock.
        try (Connection connection = dataSource.getConnection();
                PreparedStatement lock = connection.prepareStatement(
                        "SELECT id FROM wallet_account WHERE id = ? FOR UPDATE")) {
            connection.setAutoCommit(false);
            lock.setLong(1, accountId);
            try (ResultSet row = lock.executeQuery()) {
                assertThat(row.next()).isTrue();
                deposit(accountId, 50)
                        .andExpect(status().isServiceUnavailable())
                        .andExpect(header().string(HttpHeaders.RETRY_AFTER, "1"))
                        .andExpect(jsonPath("$.code").value("WALLET_BUSY"));
            } finally {
                connection.rollback();
            }
        }
        assertBalance(accountId, 0);
        deposit(accountId, 50).andExpect(status().isOk());
        assertBalance(accountId, 50);
    }

    private long createAccount(String name) throws Exception {
        var result = postJson(ACCOUNTS, "{\"name\":\"%s\"}".formatted(name))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value(name))
                .andExpect(jsonPath("$.balancePaise").value(0))
                .andReturn();
        long accountId = json.readTree(result.getResponse().getContentAsString()).get("accountId").longValue();
        assertThat(accountId).isPositive();
        assertThat(result.getResponse().getHeader(HttpHeaders.LOCATION)).endsWith(BALANCE.formatted(accountId));
        return accountId;
    }

    private ResultActions deposit(long accountId, long amount) throws Exception {
        return postJson(DEPOSITS.formatted(accountId), "{\"amountPaise\":%d}".formatted(amount));
    }

    private ResultActions transfer(long from, long to, long amount) throws Exception {
        return postJson(TRANSFERS, "{\"fromAccountId\":%d,\"toAccountId\":%d,\"amountPaise\":%d}"
                .formatted(from, to, amount));
    }

    private ResultActions postJson(String path, String body) throws Exception {
        return mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private void assertBalance(long accountId, long balancePaise) throws Exception {
        mvc.perform(get(BALANCE.formatted(accountId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountId").value(accountId))
                .andExpect(jsonPath("$.balancePaise").value(balancePaise));
    }
}
