package com.wallet.service;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class WalletOpenApiTests {
    private static final String ACCOUNTS = "/api/v1/accounts";
    private static final String BALANCE = ACCOUNTS + "/{accountId}/balance";
    private static final String DEPOSITS = ACCOUNTS + "/{accountId}/deposits";
    private static final String TRANSFERS = "/api/v1/transfers";

    private final MockMvc mvc;
    private final JsonMapper json;

    @Autowired
    WalletOpenApiTests(MockMvc mvc, JsonMapper json) {
        this.mvc = mvc;
        this.json = json;
    }

    @Test
    void documentsTheFourOperationsAndTheirInputConstraints() throws Exception {
        JsonNode document = specification();
        assertThat(document.at("/info/title").stringValue()).isEqualTo("Wallet Service API");
        assertThat(document.at("/info/version").stringValue()).isEqualTo("1.0.0");
        assertThat(document.at("/info/description").stringValue()).contains("simulated money");
        assertThat(document.path("paths").size()).isEqualTo(4);
        JsonNode create = operation(document, ACCOUNTS, "post");
        JsonNode balance = operation(document, BALANCE, "get");
        JsonNode deposit = operation(document, DEPOSITS, "post");
        JsonNode transfer = operation(document, TRANSFERS, "post");

        JsonNode name = requestSchema(document, create, "name").at("/properties/name");
        assertThat(name.path("type").stringValue()).isEqualTo("string");
        assertThat(name.path("minLength").intValue()).isEqualTo(1);
        assertThat(name.path("maxLength").intValue()).isEqualTo(100);
        assertThat(name.path("example").stringValue()).isEqualTo("Asha");
        String namePattern = name.path("pattern").stringValue();
        assertThat(namePattern).doesNotContain("(?sU)", "\\p{javaWhitespace}");
        assertThat(Pattern.compile(namePattern).matcher("\u00a0").find()).isFalse();

        for (JsonNode operation : List.of(balance, deposit)) {
            JsonNode id = parameter(operation, "accountId");
            assertThat(id.path("in").stringValue()).isEqualTo("path");
            assertThat(id.path("required").booleanValue()).isTrue();
            assertInteger(id.path("schema"));
            assertThat(id.at("/schema/exclusiveMinimum").isIntegralNumber()).isTrue();
            assertThat(id.at("/schema/exclusiveMinimum").intValue()).isZero();
        }
        for (JsonNode operation : List.of(deposit, transfer)) {
            JsonNode key = parameter(operation, "Idempotency-Key");
            assertThat(key.path("in").stringValue()).isEqualTo("header");
            assertThat(key.path("required").asBoolean(false)).isFalse();
            assertThat(key.at("/schema/type").stringValue()).isEqualTo("string");
            assertThat(key.at("/schema/minLength").intValue()).isEqualTo(1);
            assertThat(key.at("/schema/maxLength").intValue()).isEqualTo(128);
            assertThat(key.at("/schema/pattern").stringValue()).isEqualTo("^[A-Za-z0-9_-]{1,128}$");
        }
        assertThat(document.at("/components/securitySchemes").size()).isZero();

        JsonNode depositAmount = requestSchema(document, deposit, "amountPaise").at("/properties/amountPaise");
        assertPositiveInteger(depositAmount);
        assertThat(depositAmount.path("example").longValue()).isEqualTo(100000);
        JsonNode transferFields = requestSchema(document, transfer, "fromAccountId", "toAccountId", "amountPaise")
                .path("properties");
        for (String field : List.of("fromAccountId", "toAccountId", "amountPaise")) {
            assertPositiveInteger(transferFields.path(field));
        }
        assertThat(transferFields.at("/amountPaise/example").longValue()).isEqualTo(30000);
    }

    @Test
    void documentsActualSuccessResponsesAndProblemDetails() throws Exception {
        JsonNode document = specification();
        JsonNode create = operation(document, ACCOUNTS, "post").path("responses");
        JsonNode balance = operation(document, BALANCE, "get").path("responses");
        JsonNode deposit = operation(document, DEPOSITS, "post").path("responses");
        JsonNode transfer = operation(document, TRANSFERS, "post").path("responses");

        assertThat(create.at("/201/headers/Location/schema/format").stringValue()).isEqualTo("uri");
        assertThat(responseSchema(document, create.path("201")).at("/properties/name/type").stringValue())
                .isEqualTo("string");
        for (JsonNode response : List.of(create.path("201"), balance.path("200"), deposit.path("200"))) {
            assertInteger(responseSchema(document, response).at("/properties/balancePaise"));
        }
        JsonNode transferFields = responseSchema(document, transfer.path("200")).path("properties");
        assertThat(transferFields.size()).isEqualTo(5);
        for (String field : List.of("fromAccountId", "toAccountId", "amountPaise", "fromBalancePaise", "toBalancePaise")) {
            assertInteger(transferFields.path(field));
        }

        assertProblem(document, create, "400", "invalidInput", "INVALID_REQUEST");
        assertProblem(document, balance, "404", "accountNotFound", "ACCOUNT_NOT_FOUND");
        assertProblem(document, deposit, "409", "balanceLimit", "BALANCE_LIMIT_EXCEEDED");
        assertProblem(document, transfer, "400", "selfTransfer", "SELF_TRANSFER");
        assertProblem(document, transfer, "409", "insufficientFunds", "INSUFFICIENT_FUNDS");
        assertProblem(document, transfer, "409", "keyConflict", "IDEMPOTENCY_KEY_CONFLICT");
        assertProblem(document, transfer, "503", "walletBusy", "WALLET_BUSY");
        assertThat(resolve(document, transfer.path("503")).at("/headers/Retry-After/example").intValue()).isEqualTo(1);
        for (JsonNode responses : List.of(create, balance, deposit, transfer)) {
            assertProblem(document, responses, "500", "internalError", "INTERNAL_ERROR");
        }
    }

    private JsonNode specification() throws Exception {
        String body = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body);
    }

    private static JsonNode operation(JsonNode document, String path, String verb) {
        JsonNode operation = document.path("paths").path(path).path(verb);
        assertThat(operation.path("summary").stringValue()).isNotBlank();
        assertThat(operation.path("description").stringValue()).isNotBlank();
        return operation;
    }

    private static JsonNode parameter(JsonNode operation, String name) {
        for (JsonNode item : operation.path("parameters")) {
            if (name.equals(item.path("name").stringValue())) {
                return item;
            }
        }
        throw new AssertionError("Missing OpenAPI parameter " + name);
    }

    private static JsonNode requestSchema(JsonNode document, JsonNode operation, String... fields) {
        JsonNode body = operation.path("requestBody");
        assertThat(body.path("required").booleanValue()).isTrue();
        JsonNode schema = resolve(document, body.path("content").path("application/json").path("schema"));
        List<String> required = new ArrayList<>();
        schema.path("required").forEach(field -> required.add(field.stringValue()));
        assertThat(required).containsExactlyInAnyOrder(fields);
        return schema;
    }

    private static JsonNode responseSchema(JsonNode document, JsonNode response) {
        return resolve(document, response.path("content").path("application/json").path("schema"));
    }

    private static void assertPositiveInteger(JsonNode schema) {
        assertInteger(schema);
        assertThat(schema.path("minimum").intValue()).isEqualTo(1);
    }

    private static void assertInteger(JsonNode schema) {
        assertThat(schema.path("type").stringValue()).isEqualTo("integer");
        assertThat(schema.path("format").stringValue()).isEqualTo("int64");
    }

    private static void assertProblem(JsonNode document, JsonNode responses, String status, String example, String code) {
        JsonNode media = resolve(document, responses.path(status)).path("content").path("application/problem+json");
        JsonNode properties = resolve(document, media.path("schema")).path("properties");
        assertThat(properties.path("status").path("type").stringValue()).isEqualTo("integer");
        assertThat(properties.path("code").path("type").stringValue()).isEqualTo("string");
        assertThat(properties.path("errors").path("type").stringValue()).isEqualTo("array");
        assertThat(properties.has("trace")).isFalse();
        assertThat(media.at("/examples/" + example + "/value/code").stringValue()).isEqualTo(code);
        assertThat(media.at("/examples/" + example + "/value/status").intValue()).isEqualTo(Integer.parseInt(status));
    }

    private static JsonNode resolve(JsonNode document, JsonNode node) {
        return node.has("$ref") ? document.at(node.path("$ref").stringValue().substring(1)) : node;
    }
}
