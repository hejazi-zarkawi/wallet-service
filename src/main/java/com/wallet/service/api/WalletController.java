package com.wallet.service.api;

import java.net.URI;
import java.util.regex.Pattern;

import com.wallet.service.application.IdempotentWalletService;
import com.wallet.service.application.WalletException;
import com.wallet.service.application.WalletException.Reason;
import com.wallet.service.application.WalletService;
import com.wallet.service.application.WalletService.AccountBalance;
import com.wallet.service.application.WalletService.AccountDetails;
import com.wallet.service.application.WalletService.TransferResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

@RestController
@RequestMapping("/api/v1")
public class WalletController {
    private static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    private static final Pattern KEY_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,128}");

    private final WalletService wallet;
    private final IdempotentWalletService idempotentWallet;

    public WalletController(WalletService wallet, IdempotentWalletService idempotentWallet) {
        this.wallet = wallet;
        this.idempotentWallet = idempotentWallet;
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
    public AccountBalance deposit(@PathVariable @Positive long accountId,
                                  @Valid @RequestBody DepositRequest request,
                                  @RequestHeader(name = IDEMPOTENCY_KEY, required = false) @Nullable String key) {
        return idempotentWallet.deposit(validateKey(key), accountId, request.amountPaise());
    }

    @PostMapping("/transfers")
    public TransferResult transfer(@Valid @RequestBody TransferRequest request,
                                   @RequestHeader(name = IDEMPOTENCY_KEY, required = false) @Nullable String key) {
        return idempotentWallet.transfer(validateKey(key), request.fromAccountId(), request.toAccountId(),
                request.amountPaise());
    }

    private static @Nullable String validateKey(@Nullable String key) {
        if (key != null && !KEY_PATTERN.matcher(key).matches()) {
            throw new WalletException(Reason.INVALID_REQUEST,
                    "Idempotency-Key must contain 1 to 128 ASCII letters, digits, underscores, or hyphens.");
        }
        return key;
    }

    public record CreateAccountRequest(
            @NotNull @Size(max = 100)
            @jakarta.validation.constraints.Pattern(regexp = "(?sU).*[^\\s\\p{javaWhitespace}].*",
                    message = "must not be blank")
            String name) {
    }

    public record DepositRequest(@NotNull @Positive Long amountPaise) {
    }

    public record TransferRequest(@NotNull @Positive Long fromAccountId,
                                  @NotNull @Positive Long toAccountId,
                                  @NotNull @Positive Long amountPaise) {
    }
}
