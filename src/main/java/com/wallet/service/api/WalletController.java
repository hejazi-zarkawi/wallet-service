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
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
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
@Tag(name = "Wallet")
@ApiResponse(responseCode = "500", ref = "#/components/responses/InternalError")
public class WalletController {
    private static final String ACCOUNT_ID_DESCRIPTION = "Positive account ID returned when the account was created.";
    private static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    private static final String IDEMPOTENCY_KEY_PATTERN = "[A-Za-z0-9_-]{1,128}";
    private static final Pattern KEY_PATTERN = Pattern.compile(IDEMPOTENCY_KEY_PATTERN);
    private static final String IDEMPOTENCY_DESCRIPTION = """
            Optional case-sensitive key of 1 to 128 ASCII letters, digits, underscores or hyphens. \
            Deposits and transfers share one global key space.

            Reuse the same key and request values to replay the original successful response. \
            Different values or a different operation with the same key return 409.

            Failed and rolled-back operations leave an unused key available for retry. \
            Successful keys are retained for the life of the database.
            """;

    private final WalletService wallet;
    private final IdempotentWalletService idempotentWallet;

    public WalletController(WalletService wallet, IdempotentWalletService idempotentWallet) {
        this.wallet = wallet;
        this.idempotentWallet = idempotentWallet;
    }

    @PostMapping("/accounts")
    @Operation(summary = "Create an account",
            description = "Creates an account with zero paise. Supply a nonblank name up to 100 characters.")
    @ApiResponse(responseCode = "201", description = "Account created.",
            headers = @Header(name = "Location", description = "URL of the new account's balance resource.",
                    schema = @Schema(type = "string", format = "uri",
                            example = "http://localhost:8080/api/v1/accounts/1/balance")),
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = AccountDetails.class),
                    examples = @ExampleObject(value = """
                            {"accountId":1,"name":"Asha","balancePaise":0}
                            """)))
    @ApiResponse(responseCode = "400", ref = "#/components/responses/InvalidRequest")
    public ResponseEntity<AccountDetails> createAccount(@Valid @RequestBody CreateAccountRequest request) {
        AccountDetails account = wallet.createAccount(request.name());
        URI location = ServletUriComponentsBuilder.fromCurrentRequestUri()
                .path("/{accountId}/balance").buildAndExpand(account.accountId()).toUri();
        return ResponseEntity.created(location).body(account);
    }

    @GetMapping("/accounts/{accountId}/balance")
    @Operation(summary = "Get an account balance",
            description = "Returns the current balance. All monetary values are integers in paise.")
    @ApiResponse(responseCode = "200", description = "Current balance in paise.",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = AccountBalance.class),
                    examples = @ExampleObject(value = """
                            {"accountId":1,"balancePaise":70000}
                            """)))
    @ApiResponse(responseCode = "400", ref = "#/components/responses/InvalidRequest")
    @ApiResponse(responseCode = "404", ref = "#/components/responses/AccountNotFound")
    public AccountBalance getBalance(@Parameter(description = ACCOUNT_ID_DESCRIPTION, example = "1")
                                     @PathVariable @Positive long accountId) {
        return wallet.getBalance(accountId);
    }

    @PostMapping("/accounts/{accountId}/deposits")
    @Operation(summary = "Deposit paise",
            description = """
                    Adds a positive integer amount and returns the resulting balance. A deposit that would exceed \
                    the signed 64-bit balance limit is refused.
                    """)
    @ApiResponse(responseCode = "200", description = "Resulting balance or its recorded snapshot on replay.",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = AccountBalance.class),
                    examples = @ExampleObject(value = """
                            {"accountId":1,"balancePaise":100000}
                            """)))
    @ApiResponse(responseCode = "400", ref = "#/components/responses/InvalidRequest")
    @ApiResponse(responseCode = "404", ref = "#/components/responses/AccountNotFound")
    @ApiResponse(responseCode = "409", ref = "#/components/responses/DepositConflict")
    @ApiResponse(responseCode = "503", ref = "#/components/responses/WalletBusy")
    public AccountBalance deposit(@Parameter(description = ACCOUNT_ID_DESCRIPTION, example = "1")
                                  @PathVariable @Positive long accountId,
                                  @Valid @RequestBody DepositRequest request,
                                  @Parameter(description = IDEMPOTENCY_DESCRIPTION, example = "deposit-001",
                                          schema = @Schema(minLength = 1, maxLength = 128,
                                                  pattern = "^" + IDEMPOTENCY_KEY_PATTERN + "$"))
                                  @RequestHeader(name = IDEMPOTENCY_KEY, required = false) @Nullable String key) {
        return idempotentWallet.deposit(validateKey(key), accountId, request.amountPaise());
    }

    @PostMapping("/transfers")
    @Operation(summary = "Transfer paise between accounts",
            description = """
                    Debits the source and credits the destination atomically, preserving the combined balance. \
                    The accounts must differ. A transfer is refused if the source lacks funds or the destination \
                    would exceed the signed 64-bit balance limit.
                    """)
    @ApiResponse(responseCode = "200", description = "Resulting balances or their recorded snapshot on replay.",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = TransferResult.class),
                    examples = @ExampleObject(value = """
                            {"fromAccountId":1,"toAccountId":2,"amountPaise":30000,
                             "fromBalancePaise":70000,"toBalancePaise":30000}
                            """)))
    @ApiResponse(responseCode = "400", ref = "#/components/responses/InvalidTransfer")
    @ApiResponse(responseCode = "404", ref = "#/components/responses/AccountNotFound")
    @ApiResponse(responseCode = "409", ref = "#/components/responses/TransferConflict")
    @ApiResponse(responseCode = "503", ref = "#/components/responses/WalletBusy")
    public TransferResult transfer(@Valid @RequestBody TransferRequest request,
                                   @Parameter(description = IDEMPOTENCY_DESCRIPTION, example = "transfer-001",
                                           schema = @Schema(minLength = 1, maxLength = 128,
                                                   pattern = "^" + IDEMPOTENCY_KEY_PATTERN + "$"))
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
            @Schema(description = "Nonblank account name. Surrounding Unicode whitespace is trimmed.", example = "Asha")
            String name) {
    }

    public record DepositRequest(
            @NotNull @Positive @Schema(description = "Deposit amount in paise.", minimum = "1", example = "100000")
            Long amountPaise) {
    }

    public record TransferRequest(
            @NotNull @Positive @Schema(description = "Account to debit.", minimum = "1", example = "1")
            Long fromAccountId,
            @NotNull @Positive @Schema(description = "Account to credit.", minimum = "1", example = "2")
            Long toAccountId,
            @NotNull @Positive @Schema(description = "Transfer amount in paise.", minimum = "1", example = "30000")
            Long amountPaise) {
    }
}
