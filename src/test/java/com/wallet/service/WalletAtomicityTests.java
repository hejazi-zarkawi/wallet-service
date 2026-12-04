package com.wallet.service;

import java.util.UUID;

import com.wallet.service.application.WalletService;
import com.wallet.service.persistence.WalletRequestStore;
import com.wallet.service.persistence.WalletRequestStore.Balances;
import com.wallet.service.persistence.WalletRequestStore.Operation;
import com.wallet.service.persistence.WalletRequestStore.Receipt;
import com.wallet.service.persistence.WalletRequestStore.Request;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class WalletAtomicityTests {
    private final MockMvc mvc;
    private final WalletService wallet;
    private final JdbcTemplate jdbc;

    @PersistenceContext
    private EntityManager entityManager;

    @MockitoSpyBean
    private WalletRequestStore requests;

    @Autowired
    WalletAtomicityTests(MockMvc mvc, WalletService wallet, JdbcTemplate jdbc) {
        this.mvc = mvc;
        this.wallet = wallet;
        this.jdbc = jdbc;
    }

    @Test
    void rollsBackFlushedBalancesAndCompletedReceiptAfterAnUnrelatedDatabaseFailure() throws Exception {
        long source = wallet.createAccount("Source").accountId();
        long destination = wallet.createAccount("Destination").accountId();
        wallet.deposit(source, 100);
        wallet.deposit(destination, 5);
        String key = UUID.randomUUID().toString();
        String transfer = """
                {"fromAccountId":%d,"toAccountId":%d,"amountPaise":30}
                """.formatted(source, destination);
        Receipt expectedReceipt = new Receipt(
                new Request(Operation.TRANSFER, source, destination, 30), new Balances(70, 35L));
        DuplicateKeyException failure = new DuplicateKeyException("Internal SQL constraint details for audit");

        // Finish the real receipt write and flush Hibernate before injecting the failure.
        doAnswer(invocation -> {
            invocation.callRealMethod();
            entityManager.flush();
            assertThat(balanceInDatabase(source)).isEqualTo(70);
            assertThat(balanceInDatabase(destination)).isEqualTo(35);
            assertThat(requests.find(key)).contains(expectedReceipt);
            throw failure;
        }).doCallRealMethod().when(requests).complete(eq(key), any(Balances.class));

        var refused = mvc.perform(post("/api/v1/transfers").contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", key).content(transfer))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.detail").value("An unexpected error occurred."))
                .andExpect(jsonPath("$.trace").doesNotExist())
                .andReturn();

        assertThat(refused.getResolvedException()).isSameAs(failure);
        assertThat(refused.getResponse().getContentAsString()).doesNotContain(failure.getMessage());
        assertThat(balanceInDatabase(source)).isEqualTo(100);
        assertThat(balanceInDatabase(destination)).isEqualTo(5);
        assertThat(requests.find(key)).isEmpty();

        mvc.perform(post("/api/v1/transfers").contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", key).content(transfer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fromBalancePaise").value(70))
                .andExpect(jsonPath("$.toBalancePaise").value(35));
        assertThat(balanceInDatabase(source)).isEqualTo(70);
        assertThat(balanceInDatabase(destination)).isEqualTo(35);
        assertThat(requests.find(key)).contains(expectedReceipt);
    }

    private Long balanceInDatabase(long accountId) {
        return jdbc.queryForObject("SELECT balance_paise FROM wallet_account WHERE id = ?", Long.class, accountId);
    }
}
