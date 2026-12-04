package com.wallet.service;

import java.util.List;

import com.wallet.service.application.WalletException;
import com.wallet.service.application.WalletException.Reason;
import com.wallet.service.application.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class WalletConcurrencyTests {
    private final WalletService wallet;

    @Autowired
    WalletConcurrencyTests(WalletService wallet) {
        this.wallet = wallet;
    }

    @Test
    void preventsConcurrentOverspendingAndPreservesMoney() throws Exception {
        long source = account("Source", 100);
        long destination = account("Destination", 0);

        List<Boolean> outcomes = ConcurrentCalls.runTogether(10, () -> {
            try {
                wallet.transfer(source, destination, 30);
                return true;
            } catch (WalletException failure) {
                if (failure.reason() != Reason.INSUFFICIENT_FUNDS) {
                    throw failure;
                }
                return false;
            }
        });

        assertThat(outcomes).containsExactlyInAnyOrder(true, true, true, false, false, false, false, false, false, false);
        assertBalances(source, destination, 10, 90, 100);
    }

    @Test
    void conservesMoneyWhenAllConcurrentTransfersCanSucceed() throws Exception {
        long source = account("Source", 300);
        long destination = account("Destination", 50);

        var transfers = ConcurrentCalls.runTogether(8, () -> wallet.transfer(source, destination, 25));

        assertThat(transfers).hasSize(8).allSatisfy(transfer -> assertThat(transfer.amountPaise()).isEqualTo(25));
        assertBalances(source, destination, 100, 250, 350);
    }

    @Test
    void transfersInBothDirectionsWithoutLockOrderInversion() throws Exception {
        long first = account("First", 200);
        long second = account("Second", 100);

        ConcurrentCalls.runTogether(List.of(
                () -> wallet.transfer(first, second, 70),
                () -> wallet.transfer(second, first, 25)));

        assertBalances(first, second, 155, 145, 300);
    }

    @Test
    void appliesEveryConcurrentDepositToTheSameAccount() throws Exception {
        long account = account("Account", 20);

        ConcurrentCalls.runTogether(10, () -> wallet.deposit(account, 7));

        assertThat(wallet.getBalance(account).balancePaise()).isEqualTo(90);
    }

    @Test
    void mixedDepositsAndTransfersIncreaseTotalOnlyByDeposits() throws Exception {
        long first = account("First", 100);
        long second = account("Second", 20);

        ConcurrentCalls.runTogether(List.of(
                () -> wallet.transfer(first, second, 30),
                () -> wallet.transfer(first, second, 20),
                () -> wallet.transfer(second, first, 10),
                () -> wallet.deposit(first, 11),
                () -> wallet.deposit(first, 19),
                () -> wallet.deposit(second, 40)));

        assertBalances(first, second, 90, 100, 190);
    }

    private long account(String name, long startingBalance) {
        long id = wallet.createAccount(name).accountId();
        if (startingBalance > 0) {
            wallet.deposit(id, startingBalance);
        }
        return id;
    }

    private void assertBalances(long first, long second, long expectedFirst, long expectedSecond, long expectedTotal) {
        long firstBalance = wallet.getBalance(first).balancePaise();
        long secondBalance = wallet.getBalance(second).balancePaise();
        assertThat(firstBalance).isNotNegative().isEqualTo(expectedFirst);
        assertThat(secondBalance).isNotNegative().isEqualTo(expectedSecond);
        assertThat(firstBalance + secondBalance).isEqualTo(expectedTotal);
    }
}
