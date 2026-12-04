# Wallet Service

## Overview

Wallet Service is a small transactional REST API for managing simulated wallet balances. All monetary values are integer paise. A deposit adds money to one account, while a transfer moves money between accounts and preserves their combined balance.

## Features

- **Core** — create accounts, make deposits, transfer money, and retrieve balances. Transfers that would overdraw an account are refused. Automated tests cover successful and refused transfers.
- **Optional stretches** — file-backed persistence, database-backed idempotency for deposits and transfers, and concurrent transfer tests that check money conservation.

## Technology stack

| Component | Version |
| --- | --- |
| Java | 21 |
| Spring Boot | 4.0.10 |
| Spring MVC and JdbcTemplate | 7.0.11 |
| Spring Data JPA with Hibernate ORM | Boot-managed JPA starter, Hibernate 7.2.25.Final |
| Embedded H2 | 2.4.240 |
| Springdoc WebMVC UI | 3.0.3 |
| Maven Wrapper and Maven | Wrapper 3.3.4, Maven 3.10.2 |

The project uses Jakarta Bean Validation, JUnit Jupiter, and MockMvc.

## Quick start

Use JDK 21 and Git if you are cloning the repository. Run the command for your platform from the project root. The Maven Wrapper downloads Maven and the build dependencies on the first run. H2 starts with the application.

| Platform | Start |
| --- | --- |
| Windows PowerShell | `.\mvnw.cmd spring-boot:run` |
| Linux or macOS | `sh ./mvnw spring-boot:run` |

The Unix command invokes the wrapper through `sh`, so it works with the permissions tracked in Git. The local API base URL is `http://localhost:8080/api/v1`. [Swagger UI](http://localhost:8080/swagger-ui/index.html) · [OpenAPI JSON](http://localhost:8080/v3/api-docs)

## REST API

| Method | Path | Purpose |
| --- | --- | --- |
| POST | `/api/v1/accounts` | Create an account at zero balance. Returns `201` with the account and a `Location` header pointing to its balance. |
| GET | `/api/v1/accounts/{accountId}/balance` | Read the account ID and balance in paise. |
| POST | `/api/v1/accounts/{accountId}/deposits` | Add a positive integer amount and return the resulting balance. |
| POST | `/api/v1/transfers` | Transfer a positive integer amount and return both resulting balances. |

Names must contain a non-whitespace character and be at most 100 characters. The service trims surrounding Unicode whitespace. Account IDs and request amounts are positive signed 64-bit integers. Request JSON must use integer tokens for monetary values and unique field names.

### Example workflow

Run these commands in a POSIX shell with `curl`. Set `from` and `to` to the IDs returned by account creation. The values `1` and `2` below are examples.

```sh
base=http://localhost:8080/api/v1

curl -i "$base/accounts" -H 'Content-Type: application/json' -d '{"name":"Asha"}'
curl -i "$base/accounts" -H 'Content-Type: application/json' -d '{"name":"Ravi"}'

from=1
to=2
curl -sS "$base/accounts/$from/deposits" -H 'Content-Type: application/json' \
  -H "Idempotency-Key: deposit-$from" -d '{"amountPaise":100000}'

for attempt in 1 2; do
  curl -sS "$base/transfers" -H 'Content-Type: application/json' \
    -H "Idempotency-Key: transfer-$from-$to" \
    -d "{\"fromAccountId\":$from,\"toAccountId\":$to,\"amountPaise\":30000}"
  printf '\n'
done

curl -sS "$base/accounts/$from/balance"
curl -sS "$base/accounts/$to/balance"

curl -i "$base/transfers" -H 'Content-Type: application/json' \
  -d "{\"fromAccountId\":$from,\"toAccountId\":$to,\"amountPaise\":70001}"
```

With example IDs 1 and 2, account creation returns `{"accountId":1,"name":"Asha","balancePaise":0}` for the first account. The deposit returns `{"accountId":1,"balancePaise":100000}`. Both keyed transfer calls return the same result, and the balance reads remain at 70,000 and 30,000 paise.

```json
{
  "fromAccountId": 1,
  "toAccountId": 2,
  "amountPaise": 30000,
  "fromBalancePaise": 70000,
  "toBalancePaise": 30000
}
```

The last transfer is refused with `409 Conflict` and leaves both balances unchanged. Errors use `application/problem+json` with a stable `code`. Validation failures can also include field errors. Transient lock contention returns `503` with `Retry-After: 1`.

```json
{
  "type": "about:blank",
  "title": "Conflict",
  "status": 409,
  "detail": "The source account has insufficient funds.",
  "instance": "/api/v1/transfers",
  "code": "INSUFFICIENT_FUNDS"
}
```

### Idempotency

Deposits and transfers accept an optional `Idempotency-Key` of 1 to 128 ASCII letters, digits, underscores, or hyphens. Keys are case-sensitive and share one global space across both operations. A matching request replays the original successful response, including its balance snapshot. Changing the operation, account IDs, or amount returns `409 IDEMPOTENCY_KEY_CONFLICT`. Failed requests and rolled-back operations leave unused keys available. After an uncertain result or `503`, retry with the same key and payload.

## Architecture

```text
HTTP -> api -> application -> persistence -> H2
```

- `api` maps HTTP requests, validates DTOs, returns `ProblemDetail` errors, and documents the OpenAPI contract.
- `application` applies wallet rules and owns transaction boundaries. `WalletService` handles monetary operations, and `IdempotentWalletService` handles keyed requests and replay.
- `persistence` uses a JPA account repository for balances and row locks, and a JdbcTemplate receipt store for idempotency records.

## Correctness and engineering decisions

- **Integer arithmetic.** Java `long` and SQL `BIGINT` represent paise exactly. A database constraint rejects negative balances, and checked addition prevents a credit from overflowing.
- **Transactions and locks.** Spring commits the debit and credit together. A deposit takes a pessimistic write lock on one account. A transfer locks each account in a separate query, always in ascending ID order to reduce deadlock risk. Funds and overflow checks run under those locks before either balance changes.
- **Atomic idempotency.** A keyed request claims its unique primary key before locking accounts. `JpaTransactionManager` binds one JDBC connection for Hibernate and JdbcTemplate to the transaction. The claim, balance changes, and successful response snapshot commit together. A competing insert must roll back its failed transaction before reading the winning receipt in a fresh transaction.

## Testing and verification

| Command | Windows PowerShell | Linux or macOS |
| --- | --- | --- |
| Test | `.\mvnw.cmd clean test` | `sh ./mvnw clean test` |
| Build executable JAR | `.\mvnw.cmd clean package` | `sh ./mvnw clean package` |

Both clean Maven commands passed on Windows with **40 tests, zero failures, zero errors, and zero skips**. These cover successful and refused transfers, invalid inputs, overflow, concurrent deposits and opposite-direction transfers, concurrent duplicate keys, rollback after JPA and JDBC writes, and the generated OpenAPI contract.

Ten simultaneous transfers of 30 paise from a 100-paise account resulted in exactly **three successes and seven insufficient-funds refusals**, with final balances of **10 and 90 paise**.

Separate HTTP smoke checks verified the packaged JAR, all four operations, Swagger HTML and OpenAPI JSON, keyed replay, and an overdraft refusal. The deposit and transfer workflow finished with 70,000 and 30,000 paise. After restarting on the same temporary database, both balances persisted and the transfer receipt replayed without moving money again.

## Data persistence

Local runs use embedded H2 at `./data/wallet.mv.db` relative to the working directory. Start the app from the same directory to reuse the file. Schema initialization creates missing tables, and Hibernate validates the mappings. Git ignores `data/`, and `sa` is the local embedded H2 default user. Integration tests use isolated in-memory databases with the same schema.

## Design trade-offs and limitations

- The API handles simulated money and assumes trusted callers. Authentication and authorization are outside this assignment, so callers can operate on any account.
- Embedded H2 is intended for a single application instance. Production-scale performance and high availability are unverified.
- Successful idempotency keys are retained for the life of the database. The current model stores balances and request receipts without an immutable financial transaction ledger.
- One process and one relational database keep the consistency rules local. Microservices, Redis, and Kafka would add operational and transaction-coordination work beyond the assignment. Swagger UI and HTTP clients cover API exploration without a separate frontend.

## What I would change

Introduce an immutable double-entry ledger. Each transfer would write corresponding debit and credit entries in the same transaction, and each deposit would balance against a funding account. The resulting history would let operators trace individual movements, reconcile balances independently, and audit corrections through additional entries.

## Assignment completion

- [x] Account creation, deposits, transfers, and balance retrieval
- [x] Overdraft protection and automated successful and refused transfer tests
- [x] Persistent storage, idempotency keys, and concurrent transfer verification
- [x] One-command startup, executable JAR, and Swagger/OpenAPI documentation
