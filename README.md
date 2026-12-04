# Wallet Service

A simulated wallet built with Java 21, Spring Boot 4.0.10, Spring MVC, and Spring Data JPA. Create an account, deposit paise, transfer paise between accounts, and read the current balance. A transfer preserves the total balance across accounts and cannot overdraw its source.

## Run locally

Use JDK 21 and run the Maven Wrapper from the project root. The first build needs Maven Central access to populate the local cache.

| Command | Windows PowerShell | Linux or macOS |
| --- | --- | --- |
| Start | `.\mvnw.cmd spring-boot:run` | `sh ./mvnw spring-boot:run` |
| Test | `.\mvnw.cmd clean test` | `sh ./mvnw clean test` |
| Build executable JAR | `.\mvnw.cmd clean package` | `sh ./mvnw clean package` |

The Unix commands invoke the wrapper through `sh` so they work with its tracked file permissions. The application listens on `http://localhost:8080` by default. The local H2 user `sa` is the embedded development default. H2 stores data in `./data/wallet.mv.db` relative to the working directory. Start the application from the same directory to reuse the database. Git ignores `data/`.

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

curl "$base/accounts/1/deposits" -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: deposit-asha-700' -d '{"amountPaise":700}'

curl "$base/transfers" -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: transfer-asha-ravi-250' \
  -d '{"fromAccountId":1,"toAccountId":2,"amountPaise":250}'

curl "$base/accounts/1/balance"
```

The source has 450 paise and the destination has 250 paise after the transfer.

### Validation and errors

Names must be nonblank strings of up to 100 characters. The service trims surrounding Unicode whitespace before storage and rejects names made entirely of whitespace. Account IDs and monetary inputs are positive signed 64-bit integers. The JSON API rejects duplicate field names, quoted amounts, decimal values, and numbers outside the range of `long`. Clients that represent JSON numbers as IEEE 754 doubles need lossless parsing above `2^53 - 1`.

Errors use `application/problem+json` with a stable `code` field. Field validation errors include an `errors` list with field names and messages.

| Status | Codes and conditions |
| --- | --- |
| `400 Bad Request` | `INVALID_REQUEST` for invalid input, or `SELF_TRANSFER` for equal account IDs |
| `404 Not Found` | `ACCOUNT_NOT_FOUND` |
| `409 Conflict` | `INSUFFICIENT_FUNDS`, `BALANCE_LIMIT_EXCEEDED`, or `IDEMPOTENCY_KEY_CONFLICT` |
| `503 Service Unavailable` | `WALLET_BUSY` with `Retry-After: 1` for recognized transient locking failures |
| `500 Internal Server Error` | `INTERNAL_ERROR` for unexpected failures, with a generic client-facing message |

## Idempotency

Deposits and transfers accept an optional `Idempotency-Key` header. Supply a single case-sensitive key of 1–128 ASCII letters, digits, underscores, or hyphens. Both endpoints share one global key space. Each request without a key runs as a new operation.

Reusing a successful request's key with the same operation, account IDs in their original roles, and amount returns the original `200 OK` response and balance snapshot. JSON whitespace and field order have no effect. Reusing the key with a different operation or values returns `409 IDEMPOTENCY_KEY_CONFLICT`.

Successful operations consume their keys. Invalid input, business refusals, and rolled-back operations leave an unused key available. After a `503` or an uncertain response, retry with the same key and payload. Use a fresh key for a new operation.

## Architecture and storage

- `api` handles HTTP, Jakarta validation, and Spring `ProblemDetail` errors. API inputs and outputs use records.
- `application` owns wallet rules and transaction boundaries. Keyed operations open a transaction with `TransactionTemplate`, and the Spring-proxied wallet methods join it.
- `persistence` uses JPA for accounts and `JdbcTemplate` for request records. `JpaTransactionManager` binds the JDBC connection for their shared data source to the transaction, so Hibernate flushes and receipt writes commit or roll back together. `schema.sql` creates the tables only when absent, and Hibernate validates the mappings. Account balances use `BIGINT NOT NULL` with a nonnegative check. Tests use isolated in-memory H2 databases with the same schema.

A keyed operation inserts a claim into `wallet_request` before taking any account locks. The primary key lets one transaction claim a key. Its balance changes and recorded snapshot commit together. A duplicate insert rolls back before a fresh transaction reads the winner's receipt. If the winner rolls back, a waiting request can claim the key. A lock wait that exceeds the timeout returns the retryable `503`.

A deposit locks one account with `PESSIMISTIC_WRITE`. A transfer locks each account in a separate query, always in ascending ID order. This prevents cycles among account locks. With both locks held, the service checks funds and overflow before changing either balance, then commits the debit and credit together.

## Verification status

The four core operations, optional idempotency, concurrent operation verification, and file-based persistence passed the final audit checks. Both `clean test` and `clean package` passed on Windows with JDK 21.0.10 and Maven 3.10.2. Each ran **38 tests with zero failures, errors, or skips**. A focused rollback test flushed both account updates and read them alongside the completed receipt through JDBC. After an injected failure, both balances and the receipt rolled back and the same key could be retried.

The concurrency and idempotency suites also passed **three additional runs of 18 tests each**, with zero failures, errors, or skips. A start latch releases independent workers after fixture transactions commit. Tests bound execution and shut down the executors. Only `INSUFFICIENT_FUNDS` counts toward refused transfers.

| Concurrent scenario | Verified result in paise |
| --- | --- |
| Ten transfers of 30 from a 100-paise source | 3 successes, 7 insufficient-funds refusals, balances 10 and 90, total 100 |
| Eight funded transfers | 8 successes, balances 100 and 250, total 350 |
| Opposite-direction transfers | Both succeeded, balances 155 and 145, total 300 |
| Ten deposits into one account | All applied, final balance 90 |
| Mixed transfers and deposits | Balances 90 and 100, total 190 after 70 paise in deposits |

The duplicate-request tests sent eight matching requests for each operation and verified a single balance change and identical responses. Separate HTTP smoke checks verified Windows wrapper startup and all four endpoints on the packaged JAR. A matching key replayed the original response, a conflicting key returned `409`, and an overdraft left both balances at 75 and 30 paise. After restarting on the same temporary file-backed database, deposit and transfer receipts replayed and the live balances remained 75 and 30 paise.

## Remaining work and limitations

- Swagger/OpenAPI and final submission preparation remain pending.
- This service uses simulated money and assumes trusted callers. Callers can operate on any account since authentication and account ownership checks are outside the demo.
- Embedded H2 is intended for a single instance. Production-scale performance and high availability are outside the verified scope.
- Successful keys are retained for the life of the database. The service stores current balances and replay receipts. An immutable transaction history would require a ledger.

## Production improvement

Use an immutable double-entry ledger. Record every transfer as balanced debit and credit entries in one database transaction, and record each deposit against a funding account. This provides an audit trail and lets balances be reconciled independently of any cached balance. A secondary improvement would be moving from embedded H2 to PostgreSQL for multiple application instances.
