package com.wallet.service.api;

import java.util.List;
import java.util.Map;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;

@Configuration(proxyBeanMethods = false)
class WalletOpenApiConfiguration {
    private static final String PROBLEM = "#/components/schemas/WalletProblem";
    private static final String ACCOUNTS = "/api/v1/accounts";
    private static final String BALANCE = ACCOUNTS + "/1/balance";
    private static final String DEPOSITS = ACCOUNTS + "/1/deposits";
    private static final String TRANSFERS = "/api/v1/transfers";
    private static final String OPENAPI_NAME_PATTERN =
            "[^\\u0009-\\u000D\\u001C-\\u0020\\u0085\\u00A0\\u1680\\u2000-\\u200A\\u2028-\\u2029\\u202F\\u205F\\u3000]";

    @Bean
    OpenAPI walletOpenApi() {
        Example invalidBody = example(HttpStatus.BAD_REQUEST, "INVALID_REQUEST",
                "The request body must be valid JSON with the expected field types.", ACCOUNTS);
        Example keyConflict = example(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_CONFLICT",
                "The idempotency key was already used for a different wallet request.", TRANSFERS);
        String overflow = "The credit would exceed the balance limit.";

        Components components = new Components()
                .addSchemas("WalletProblem", problemSchema())
                .addResponses("InvalidRequest", problem("Invalid input.", Map.of("invalidInput", invalidBody)))
                .addResponses("InvalidTransfer", problem("Invalid input or a self-transfer.", Map.of(
                        "invalidInput", example(HttpStatus.BAD_REQUEST, "INVALID_REQUEST",
                                "The request body must be valid JSON with the expected field types.", TRANSFERS),
                        "selfTransfer", example(HttpStatus.BAD_REQUEST, "SELF_TRANSFER",
                                "Choose two different accounts for a transfer.", TRANSFERS))))
                .addResponses("AccountNotFound", problem("A requested account does not exist.", Map.of(
                        "accountNotFound", example(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND",
                                "Account 1 was not found.", BALANCE))))
                .addResponses("DepositConflict", problem("Balance overflow or idempotency key conflict.", Map.of(
                        "balanceLimit", example(HttpStatus.CONFLICT, "BALANCE_LIMIT_EXCEEDED", overflow, DEPOSITS),
                        "keyConflict", example(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_CONFLICT",
                                "The idempotency key was already used for a different wallet request.", DEPOSITS))))
                .addResponses("TransferConflict", problem("Insufficient funds, balance overflow, or key conflict.", Map.of(
                        "insufficientFunds", example(HttpStatus.CONFLICT, "INSUFFICIENT_FUNDS",
                                "The source account has insufficient funds.", TRANSFERS),
                        "balanceLimit", example(HttpStatus.CONFLICT, "BALANCE_LIMIT_EXCEEDED", overflow, TRANSFERS),
                        "keyConflict", keyConflict)))
                .addResponses("WalletBusy", problem("Transient lock contention. Retry shortly.", Map.of(
                        "walletBusy", example(HttpStatus.SERVICE_UNAVAILABLE, "WALLET_BUSY",
                                "The wallet is busy. Retry the request shortly.", TRANSFERS)))
                        .addHeaderObject("Retry-After", new Header().description("Retry delay in seconds.")
                                .schema(new IntegerSchema()).example(1)))
                .addResponses("InternalError", problem("An unexpected error occurred.", Map.of(
                        "internalError", example(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR",
                                "An unexpected error occurred.", TRANSFERS))));

        return new OpenAPI()
                .info(new Info().title("Wallet Service API").version("1.0.0").description("""
                        A transactional wallet REST API supporting integer-paise balances, atomic transfers, \
                        concurrent operations, persistent storage and optional idempotency. \
                        This application operates on simulated money.
                        """))
                .components(components);
    }

    @Bean
    OpenApiCustomizer accountNameSchema() {
        return api -> {
            Schema<?> request = api.getComponents().getSchemas()
                    .get(WalletController.CreateAccountRequest.class.getSimpleName());
            if (request != null) {
                // The scanner copies Java's regex into the schema. Publish its ECMAScript equivalent.
                Schema<?> name = request.getProperties().get("name");
                name.setPattern(OPENAPI_NAME_PATTERN);
                name.setMinLength(1);
            }
        };
    }

    private static Schema<?> problemSchema() {
        return new ObjectSchema()
                .required(List.of("type", "title", "status", "detail", "instance", "code"))
                .addProperty("type", new StringSchema().format("uri-reference"))
                .addProperty("title", new StringSchema())
                .addProperty("status", new IntegerSchema())
                .addProperty("detail", new StringSchema())
                .addProperty("instance", new StringSchema().format("uri-reference"))
                .addProperty("code", new StringSchema().description("Stable wallet error code."))
                .addProperty("errors", new ArraySchema()
                        .items(new ObjectSchema().required(List.of("field", "message"))
                                .addProperty("field", new StringSchema()).addProperty("message", new StringSchema()))
                        .description("Field validation errors, when available."));
    }

    private static ApiResponse problem(String description, Map<String, Example> examples) {
        MediaType media = new MediaType().schema(new Schema<>().$ref(PROBLEM));
        examples.forEach(media::addExamples);
        return new ApiResponse().description(description)
                .content(new Content().addMediaType("application/problem+json", media));
    }

    private static Example example(HttpStatus status, String code, String detail, String instance) {
        return new Example().value(Map.of(
                "type", "about:blank", "title", status.getReasonPhrase(), "status", status.value(),
                "detail", detail, "instance", instance, "code", code));
    }
}
