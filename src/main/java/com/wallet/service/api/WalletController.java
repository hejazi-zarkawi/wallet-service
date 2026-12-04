package com.wallet.service.api;

import java.net.URI;

import com.wallet.service.application.WalletService;
import com.wallet.service.application.WalletService.AccountBalance;
import com.wallet.service.application.WalletService.AccountDetails;
import com.wallet.service.application.WalletService.TransferResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

@RestController
@RequestMapping("/api/v1")
public class WalletController {
    private final WalletService wallet;

    public WalletController(WalletService wallet) {
        this.wallet = wallet;
    }

    @PostMapping("/accounts")
    public ResponseEntity<AccountDetails> createAccount(@Valid @RequestBody CreateAccountRequest request) {
        AccountDetails account = wallet.createAccount(request.name());
        URI location = ServletUriComponentsBuilder.fromCurrentRequestUri()
                .path("/{accountId}/balance").buildAndExpand(account.accountId()).toUri();
        return ResponseEntity.created(location).body(account);
    }

    @GetMapping("/accounts/{accountId}/balance")
    public AccountBalance getBalance(@PathVariable @Positive long accountId) {
        return wallet.getBalance(accountId);
    }

    @PostMapping("/accounts/{accountId}/deposits")
    public AccountBalance deposit(@PathVariable @Positive long accountId, @Valid @RequestBody DepositRequest request) {
        return wallet.deposit(accountId, request.amountPaise());
    }

    @PostMapping("/transfers")
    public TransferResult transfer(@Valid @RequestBody TransferRequest request) {
        return wallet.transfer(request.fromAccountId(), request.toAccountId(), request.amountPaise());
    }

    public record CreateAccountRequest(@NotBlank @Size(max = 100) String name) {
    }

    public record DepositRequest(@NotNull @Positive Long amountPaise) {
    }

    public record TransferRequest(@NotNull @Positive Long fromAccountId,
                                  @NotNull @Positive Long toAccountId,
                                  @NotNull @Positive Long amountPaise) {
    }
}
