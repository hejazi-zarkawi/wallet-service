# Wallet Service

A simulated wallet built with Java 21, Spring Boot 4.0.10, Spring MVC, and Spring Data JPA. Create an account, deposit paise, transfer paise between accounts, and read the current balance. A transfer preserves the total balance across accounts and cannot overdraw its source.

## Run locally

Use JDK 21 and run the Maven Wrapper from the project root. The first build needs Maven Central access to populate the local cache.

| Command | Windows PowerShell | Linux or macOS |
| --- | --- | --- |
| Start | `.\mvnw.cmd spring-boot:run` | `./mvnw spring-boot:run` |
| Test | `.\mvnw.cmd clean test` | `./mvnw clean test` |
| Build executable JAR | `.\mvnw.cmd clean package` | `./mvnw clean package` |

The application listens on `http://localhost:8080` by default. H2 stores local data in `./data/wallet.mv.db` relative to the working directory. Start the application from the same directory to reuse that database. Git ignores `data/`.

## REST API

| Method and path | JSON request | Success |
| --- | --- | --- |
| `POST /api/v1/accounts` | `name` | `201 Created` with `accountId`, `name`, and `balancePaise`. The `Location` header points to the new account’s balance URL. |
| `GET /api/v1/accounts/{accountId}/balance` | — | `200 OK` with `accountId` and `balancePaise` |
| `POST /api/v1/accounts/{accountId}/deposits` | `amountPaise` | `200 OK` with `accountId` and the updated `balancePaise` |
| `POST /api/v1/transfers` | `fromAccountId`, `toAccountId`, `amountPaise` | `200 OK` with both IDs, `amountPaise`, `fromBalancePaise`, and `toBalancePaise` |

### Example requests

Create two accounts and use the returned IDs in the remaining requests. These examples assume IDs `1` and `2`.

```sh
base=http://localhost:8080/api/v1

curl -i "$base/accounts" -H 'Content-Type: application/json' -d '{"name":"Asha"}'
curl -i "$base/accounts" -H 'Content-Type: application/json' -d '{"name":"Ravi"}'

curl "$base/accounts/1/deposits" -H 'Content-Type: application/json' -d '{"amountPaise":700}'

curl "$base/transfers" -H 'Content-Type: application/json' \
  -d '{"fromAccountId":1,"toAccountId":2,"amountPaise":250}'

curl "$base/accounts/1/balance"
```

The source has 450 paise and the destination has 250 paise after the transfer.

### Validation and errors

Names must be nonblank strings of up to 100 characters. The service trims surrounding whitespace before storage. Account IDs and monetary inputs are positive signed 64-bit integers. The JSON API rejects quoted amounts, decimal values, and numbers outside the range of `long`. Clients that represent JSON numbers as IEEE 754 doubles need lossless parsing above `2^53 - 1`.

Errors use `application/problem+json` with a stable `code` field. Field validation errors include an `errors` list with field names and messages.

| Status | Codes and conditions |
| --- | --- |
| `400 Bad Request` | `INVALID_REQUEST` for invalid input, or `SELF_TRANSFER` for equal account IDs |
| `404 Not Found` | `ACCOUNT_NOT_FOUND` |
| `409 Conflict` | `INSUFFICIENT_FUNDS` or `BALANCE_LIMIT_EXCEEDED` |
| `503 Service Unavailable` | `WALLET_BUSY` with `Retry-After: 1` for recognized transient locking failures |
| `500 Internal Server Error` | `INTERNAL_ERROR` for unexpected failures, with a generic client-facing message |

## Architecture and storage

- `api` handles HTTP, Jakarta validation, and Spring `ProblemDetail` errors. API inputs and outputs use records.
- `application` owns the wallet rules and transaction boundaries. Deposit and transfer each run in one Spring-managed transaction.
- `persistence` contains the account entity and repository. `schema.sql` creates `wallet_account` only when absent. It uses a generated primary key and a `BIGINT NOT NULL` balance with a zero default and a nonnegative check. Hibernate validates mappings at startup. Integration tests use a separate in-memory H2 database with the same schema.

A deposit locks its account with `PESSIMISTIC_WRITE`. A transfer makes two separate locking queries in ascending account ID order, regardless of transfer direction. Writers sharing an account wait for the lock holder to finish before checking the balance. A consistent order prevents cycles between account locks. Funds and overflow checks happen under those locks before either balance changes. The debit and credit commit together, and a failed transaction rolls both back.

## Verification status

The four core operations are implemented. Both `clean test` and `clean package` passed through the wrapper with Maven 3.10.2 on Windows and JDK 21.0.10. Each command ran 17 integration cases with zero failures, errors, or skips. Tests exercise the real Spring context and H2 through MockMvc. They cover successful and refused transfers, validation, missing accounts, overflow, unchanged balances after refusals, and a real lock timeout.

A separate smoke check started the packaged JAR, created and funded two accounts through HTTP, and verified that both balances persisted after restarting against the same file-backed H2 database.

## Remaining work and limitations

- Database-backed idempotency is pending. `Idempotency-Key` will be optional for deposits and transfers. Until it is implemented, repeating a successful monetary request can apply it again.
- Concurrent transfer tests that verify conservation of funds and OpenAPI documentation are pending.
- Embedded H2 and the current API are intended for a local, single-instance simulation.

## Production improvement

Use an immutable double-entry ledger. Record every transfer as balanced debit and credit entries in one database transaction, and record each deposit against a funding account. This provides an audit trail and lets balances be reconciled independently of any cached balance. A secondary improvement would be moving from embedded H2 to PostgreSQL for multiple application instances.
