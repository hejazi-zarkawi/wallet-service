package com.wallet.service;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;

import com.wallet.service.application.WalletService;
import com.wallet.service.persistence.WalletRequestStore;
import com.wallet.service.persistence.WalletRequestStore.Balances;
import com.wallet.service.persistence.WalletRequestStore.Operation;
import com.wallet.service.persistence.WalletRequestStore.Receipt;
import com.wallet.service.persistence.WalletRequestStore.Request;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class WalletIdempotencyTests {
    private static final String KEY_HEADER = "Idempotency-Key";
    private static final String DEPOSITS = "/api/v1/accounts/%d/deposits";
    private static final String TRANSFERS = "/api/v1/transfers";

    private final MockMvc mvc;
    private final WalletService wallet;
    private final WalletRequestStore requests;
    private final JdbcTemplate jdbc;
    private final DataSource dataSource;

    @Autowired
    WalletIdempotencyTests(MockMvc mvc, WalletService wallet, WalletRequestStore requests,
                           JdbcTemplate jdbc, DataSource dataSource) {
        this.mvc = mvc;
        this.wallet = wallet;
        this.requests = requests;
        this.jdbc = jdbc;
        this.dataSource = dataSource;
    }

    @Test
    void replaysOriginalDepositAfterTheBalanceChanges() throws Exception {
        long account = account("Account", 0);
        String key = "d".repeat(128);
        String original = successful(deposit(account, 30, key)
                .andExpect(jsonPath("$.balancePaise").value(30)));
        wallet.deposit(account, 7);

        assertThat(successful(deposit(account, 30, key))).isEqualTo(original);
        assertThat(balance(account)).isEqualTo(37);
        assertThat(requests.find(key)).contains(new Receipt(
                new Request(Operation.DEPOSIT, account, null, 30), new Balances(30, null)));
    }

    @Test
    void replaysOriginalTransferForEquivalentJsonAfterBalancesChange() throws Exception {
        long source = account("Source", 100);
        long destination = account("Destination", 5);
        String key = newKey();
        String original = successful(transfer(source, destination, 30, key)
                .andExpect(jsonPath("$.fromBalancePaise").value(70))
                .andExpect(jsonPath("$.toBalancePaise").value(35)));
        wallet.deposit(source, 4);
        wallet.deposit(destination, 2);

        String reordered = "{ \"amountPaise\" : 30, \"toAccountId\" : %d, \"fromAccountId\" : %d }"
                .formatted(destination, source);
        assertThat(successful(postJson(TRANSFERS, reordered, key))).isEqualTo(original);
        assertThat(balance(source)).isEqualTo(74);
        assertThat(balance(destination)).isEqualTo(37);
        assertThat(requests.find(key)).contains(new Receipt(
                new Request(Operation.TRANSFER, source, destination, 30), new Balances(70, 35L)));
    }

    @Test
    void appliesConcurrentDuplicateDepositsOnce() throws Exception {
        long account = account("Account", 20);
        String key = newKey();

        List<String> responses = ConcurrentCalls.runTogether(8, () -> successful(deposit(account, 17, key)));

        assertThat(responses).hasSize(8).containsOnly(responses.getFirst());
        assertThat(responses.getFirst()).contains("\"balancePaise\":37");
        assertThat(balance(account)).isEqualTo(37);
        assertThat(requests.find(key)).contains(new Receipt(
                new Request(Operation.DEPOSIT, account, null, 17), new Balances(37, null)));
    }

    @Test
    void treatsKeysThatDifferOnlyInCaseAsDistinct() throws Exception {
        long account = account("Account", 0);
        String suffix = newKey();
        String firstKey = "Deposit-" + suffix;
        String secondKey = "deposit-" + suffix;

        String original = successful(deposit(account, 20, firstKey));
        assertThat(successful(deposit(account, 15, secondKey))).contains("\"balancePaise\":35");

        assertThat(successful(deposit(account, 20, firstKey))).isEqualTo(original);
        assertThat(balance(account)).isEqualTo(35);
        assertThat(requests.find(firstKey)).contains(new Receipt(
                new Request(Operation.DEPOSIT, account, null, 20), new Balances(20, null)));
        assertThat(requests.find(secondKey)).contains(new Receipt(
                new Request(Operation.DEPOSIT, account, null, 15), new Balances(35, null)));
    }

    @Test
    void appliesConcurrentDuplicateTransfersOnce() throws Exception {
        long source = account("Source", 100);
        long destination = account("Destination", 0);
        String key = newKey();

        List<String> responses = ConcurrentCalls.runTogether(8,
                () -> successful(transfer(source, destination, 60, key)));

        assertThat(responses).hasSize(8).containsOnly(responses.getFirst());
        assertThat(responses.getFirst()).contains("\"fromBalancePaise\":40", "\"toBalancePaise\":60");
        assertThat(balance(source)).isEqualTo(40);
        assertThat(balance(destination)).isEqualTo(60);
        assertThat(requests.find(key)).contains(new Receipt(
                new Request(Operation.TRANSFER, source, destination, 60), new Balances(40, 60L)));
    }

    @Test
    void rejectsChangesToTheAmountEitherAccountIdOrTheOperation() throws Exception {
        long source = account("Source", 100);
        long destination = account("Destination", 5);
        long other = account("Other", 100);
        String key = newKey();
        successful(transfer(source, destination, 30, key));

        assertConflict(transfer(source, destination, 31, key));
        assertConflict(transfer(other, destination, 30, key));
        assertConflict(transfer(source, other, 30, key));
        assertConflict(deposit(source, 30, key));
        assertThat(balance(source)).isEqualTo(70);
        assertThat(balance(destination)).isEqualTo(35);
        assertThat(balance(other)).isEqualTo(100);
        assertThat(requests.find(key)).contains(new Receipt(
                new Request(Operation.TRANSFER, source, destination, 30), new Balances(70, 35L)));
    }

    @Test
    void onlyOneOfTwoDifferentConcurrentRequestsCanClaimTheKey() throws Exception {
        long account = account("Account", 0);
        String key = newKey();

        List<MockHttpServletResponse> responses = ConcurrentCalls.runTogether(List.of(
                () -> deposit(account, 10, key).andReturn().getResponse(),
                () -> deposit(account, 20, key).andReturn().getResponse()));

        assertThat(responses).extracting(MockHttpServletResponse::getStatus).containsExactlyInAnyOrder(200, 409);
        long winningAmount = responses.getFirst().getStatus() == 200 ? 10 : 20;
        assertThat(balance(account)).isEqualTo(winningAmount);
        assertThat(requests.find(key)).contains(new Receipt(
                new Request(Operation.DEPOSIT, account, null, winningAmount), new Balances(winningAmount, null)));
    }

    @Test
    void appliesEveryUnkeyedRequestWithoutWritingAReceipt() throws Exception {
        long source = account("Source", 0);
        long destination = account("Destination", 0);

        successful(deposit(source, 50, null));
        successful(deposit(source, 50, null));
        successful(transfer(source, destination, 20, null));
        successful(transfer(source, destination, 20, null));

        assertThat(balance(source)).isEqualTo(60);
        assertThat(balance(destination)).isEqualTo(40);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM wallet_request WHERE account_id = ? OR destination_account_id = ?
                """, Long.class, source, destination)).isZero();
    }

    @Test
    void leavesTheKeyAvailableAfterValidationAndBusinessRefusals() throws Exception {
        long source = account("Source", 10);
        long destination = account("Destination", 0);
        String key = newKey();

        transfer(source, destination, 0, key).andExpect(status().isBadRequest());
        assertThat(requests.find(key)).isEmpty();
        transfer(source, source, 25, key).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("SELF_TRANSFER"));
        assertThat(requests.find(key)).isEmpty();
        transfer(source, destination, 25, key).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_FUNDS"));
        assertThat(requests.find(key)).isEmpty();
        assertThat(balance(source)).isEqualTo(10);
        assertThat(balance(destination)).isZero();

        wallet.deposit(source, 20);
        successful(transfer(source, destination, 25, key));
        assertThat(balance(source)).isEqualTo(5);
        assertThat(balance(destination)).isEqualTo(25);
        assertThat(requests.find(key)).contains(new Receipt(
                new Request(Operation.TRANSFER, source, destination, 25), new Balances(5, 25L)));
    }

    @Test
    void rejectsDuplicateJsonMembersBeforeWritingBalancesOrAReceipt() throws Exception {
        long source = account("Source", 100);
        long destination = account("Destination", 0);
        String key = newKey();
        String ambiguous = """
                {"amountPaise":0,"amountPaise":25,"fromAccountId":%d,"toAccountId":%d}
                """.formatted(source, destination);

        postJson(TRANSFERS, ambiguous, key).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        assertThat(requests.find(key)).isEmpty();
        assertThat(balance(source)).isEqualTo(100);
        assertThat(balance(destination)).isZero();
    }

    @Test
    void returns503WhenAKeyClaimTimesOutAndAllowsRetryAfterRollback() throws Exception {
        long account = account("Account", 0);
        String key = newKey();

        // Hold the key in a different, uncommitted transaction without taking any account locks.
        try (Connection holder = dataSource.getConnection();
                PreparedStatement claim = holder.prepareStatement("""
                        INSERT INTO wallet_request (request_key, operation, account_id, amount_paise)
                        VALUES (?, 'DEPOSIT', ?, 30)
                        """)) {
            holder.setAutoCommit(false);
            claim.setString(1, key);
            claim.setLong(2, account);
            claim.executeUpdate();
            try {
                deposit(account, 30, key).andExpect(status().isServiceUnavailable())
                        .andExpect(header().string(HttpHeaders.RETRY_AFTER, "1"))
                        .andExpect(jsonPath("$.code").value("WALLET_BUSY"));
            } finally {
                holder.rollback();
            }
        }

        assertThat(requests.find(key)).isEmpty();
        assertThat(balance(account)).isZero();
        successful(deposit(account, 30, key));
        assertThat(balance(account)).isEqualTo(30);
        assertThat(requests.find(key)).contains(new Receipt(
                new Request(Operation.DEPOSIT, account, null, 30), new Balances(30, null)));
    }

    @Test
    void rollsBackTheClaimWhenAnAccountLockTimesOut() throws Exception {
        long account = account("Account", 0);
        String key = newKey();
        try (Connection holder = dataSource.getConnection();
                PreparedStatement lock = holder.prepareStatement(
                        "SELECT id FROM wallet_account WHERE id = ? FOR UPDATE")) {
            holder.setAutoCommit(false);
            lock.setLong(1, account);
            try (ResultSet row = lock.executeQuery()) {
                assertThat(row.next()).isTrue();
                deposit(account, 30, key).andExpect(status().isServiceUnavailable())
                        .andExpect(jsonPath("$.code").value("WALLET_BUSY"));
                assertThat(requests.find(key)).isEmpty();
                assertThat(balance(account)).isZero();
            } finally {
                holder.rollback();
            }
        }

        successful(deposit(account, 30, key));
        assertThat(balance(account)).isEqualTo(30);
        assertThat(requests.find(key)).contains(new Receipt(
                new Request(Operation.DEPOSIT, account, null, 30), new Balances(30, null)));
    }

    @Test
    void rejectsBlankOversizedMalformedAndRepeatedKeyHeaders() throws Exception {
        long source = account("Source", 50);
        long destination = account("Destination", 0);
        for (String key : List.of("", " ", "has space", "x".repeat(129))) {
            deposit(source, 10, key).andExpect(status().isBadRequest());
            transfer(source, destination, 10, key).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        mvc.perform(post(DEPOSITS.formatted(source)).contentType(MediaType.APPLICATION_JSON)
                        .header(KEY_HEADER, "first", "second").content("{\"amountPaise\":10}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        assertThat(balance(source)).isEqualTo(50);
        assertThat(balance(destination)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallet_request WHERE account_id = ?",
                Long.class, source)).isZero();
    }

    private long account(String name, long openingBalance) {
        long id = wallet.createAccount(name).accountId();
        if (openingBalance > 0) {
            wallet.deposit(id, openingBalance);
        }
        return id;
    }

    private long balance(long account) {
        return wallet.getBalance(account).balancePaise();
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }

    private ResultActions deposit(long account, long amount, @Nullable String key) throws Exception {
        return postJson(DEPOSITS.formatted(account), "{\"amountPaise\":%d}".formatted(amount), key);
    }

    private ResultActions transfer(long from, long to, long amount, @Nullable String key) throws Exception {
        return postJson(TRANSFERS, "{\"fromAccountId\":%d,\"toAccountId\":%d,\"amountPaise\":%d}"
                .formatted(from, to, amount), key);
    }

    private ResultActions postJson(String path, String body, @Nullable String key) throws Exception {
        MockHttpServletRequestBuilder request = post(path).contentType(MediaType.APPLICATION_JSON).content(body);
        if (key != null) {
            request.header(KEY_HEADER, key);
        }
        return mvc.perform(request);
    }

    private static String successful(ResultActions response) throws Exception {
        return response.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private static void assertConflict(ResultActions response) throws Exception {
        response.andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_CONFLICT"));
    }
}
