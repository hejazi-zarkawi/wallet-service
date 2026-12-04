package com.wallet.service.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "wallet_account")
public class WalletAccount {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(name = "balance_paise", nullable = false)
    private long balancePaise;

    protected WalletAccount() {
    }

    public WalletAccount(String name) {
        this.name = name;
    }

    public long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public long getBalancePaise() {
        return balancePaise;
    }

    public void updateBalance(long balancePaise) {
        this.balancePaise = balancePaise;
    }
}
