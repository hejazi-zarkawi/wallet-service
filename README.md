# Wallet Service

A simulated Spring Boot wallet service. Accounts start at zero and hold balances in paise. Deposits increase the total balance across accounts, and transfers move money between accounts without changing that total or letting an account go below zero.

## Requirements

- Create an account, deposit money, transfer money between accounts, and read an account balance.
- Refuse transfers that would overdraw the source. Include automated tests for a successful transfer and a refused transfer.
- Implement idempotent deposits and transfers, concurrent transfer tests that check conservation of funds, and persistence across restarts.
- Submit readable code in a public Git repository free of secrets and employer code, with one-command startup, automated tests, run instructions, and one production change. Live deployment is optional. The target is approximately one hour after planning, subject to build setup.

## Current implementation status

- The **inspected scaffold** contains `WalletServiceApplication` and one generated `contextLoads` test under `com.wallet.service`. `application.yaml` only sets the application name.
- The **configured versions** are Java 21 and Spring Boot 4.0.10. The POM includes Spring MVC, Spring Data JPA, validation, runtime H2, the H2 console module, and the MVC, JPA, and validation test starters. The script-only Maven Wrapper 3.3.4 targets Apache Maven 3.10.2. Keep these versions. Boot's published requirements include Java 21 and Maven 3.10.2. [Spring Boot system requirements](https://docs.spring.io/spring-boot/4.0/system-requirements.html), [Maven 3.10.2 release notes](https://maven.apache.org/docs/3.10.2/release-notes.html)
- The **verified local JDK** is 21.0.10. The Windows wrapper failed before Maven started with its default cache. With a writable temporary cache it reached the download step and could not connect to Maven Central. Application startup and the generated test remain unverified.
- All wallet endpoints, schema and database profiles, transaction and idempotency behavior, wallet tests, OpenAPI docs, and public repository setup are **pending approval and implementation**.

## Run and test commands

These are the intended commands from the project root with JDK 21. A fresh cache needs access to Maven Central. Startup and test execution still need verification.

| Environment | Start the application | Run the tests |
| --- | --- | --- |
| Windows PowerShell | `.\mvnw.cmd spring-boot:run` | `.\mvnw.cmd test` |
| macOS or Linux | `./mvnw spring-boot:run` | `./mvnw test` |

Planned local endpoints are `http://localhost:8080/v3/api-docs` and `http://localhost:8080/swagger-ui/index.html`. Use a `springdoc-openapi-starter-webmvc-ui` release from the 3.0.x line for Boot 4.0.x and verify both routes. [Springdoc compatibility matrix](https://springdoc.org/#what-is-the-compatibility-matrix-of-springdoc-openapi-with-spring-boot)

## Proposed architecture

Keep the existing application package and use three child packages with constructor injection.

| Package | Responsibilities |
| --- | --- |
| `com.wallet.service.api` | Controllers, Java record request and response DTOs, and a global exception handler |
| `com.wallet.service.application` | A wallet service for business rules, transaction boundaries, and idempotency orchestration |
| `com.wallet.service.persistence` | Two JPA entities, an account repository with a locking query, and a small idempotency store for explicit inserts and lookups |

Use a relative file-backed H2 URL such as `jdbc:h2:file:./data/wallet` for local runs. Use a dedicated test profile with a unique in-memory H2 database per test application context. Initialize both with one checked-in `schema.sql` using guarded `CREATE TABLE` statements, `spring.sql.init.mode=always`, and `spring.jpa.hibernate.ddl-auto=validate`. Configure a finite H2 lock wait and keep the console disabled. Ignore the local `data/` directory before publishing. [Spring Boot SQL initialization](https://docs.spring.io/spring-boot/how-to/data-initialization.html), [H2 lock timeout](https://h2database.com/html/commands.html#set_lock_timeout)

### Database schema

| Table | Columns and constraints |
| --- | --- |
| `wallet_account` | `id BIGINT` generated identity primary key. `balance_paise BIGINT NOT NULL DEFAULT 0` with `CHECK (balance_paise >= 0)`. |
| `wallet_request` | `request_key VARCHAR(128)` case-sensitive primary key, `operation VARCHAR(8) NOT NULL` constrained to `DEPOSIT` or `TRANSFER`, `account_id BIGINT NOT NULL` positive, `destination_account_id BIGINT` null for deposits and positive and distinct from `account_id` for transfers, and `amount_paise BIGINT NOT NULL` greater than zero. `outcome VARCHAR(24)` holds `APPLIED`, `ACCOUNT_NOT_FOUND`, `INSUFFICIENT_FUNDS`, or `BALANCE_LIMIT_EXCEEDED`. `account_balance_paise` and `destination_balance_paise` are nullable `BIGINT` columns and nonnegative when present. An applied deposit requires only the first balance, an applied transfer requires both, and a refusal or an in-flight claim has neither. |

`wallet_request.account_id` is the deposit account or the transfer source. Both request IDs are stored as submitted data without foreign keys so an account lookup failure can be replayed. The initial key insert has a null outcome inside the transaction. The service assigns a final outcome before commit. The two primary keys cover the planned lookups.

## Proposed HTTP API

Request IDs and amounts are positive signed 64-bit integers. Balance fields can be zero. Monetary JSON values use integer tokens in paise. Reject missing fields, fractional values, quoted amounts, out-of-range numbers, and self-transfers. Clients that use IEEE 754 doubles for JSON numbers need a lossless parser for integers above `2^53 - 1`.

| Method and path | Request body | Success response |
| --- | --- | --- |
| `POST /accounts` | None | `201 Created`, `Location: /accounts/1`, and `{"accountId":1,"balancePaise":0}` |
| `GET /accounts/{accountId}` | None | `200 OK` with `{"accountId":1,"balancePaise":500}` |
| `POST /accounts/{accountId}/deposits` | `{"amountPaise":500}` | `200 OK` with `{"accountId":1,"balancePaise":500}` |
| `POST /transfers` | `{"sourceAccountId":1,"destinationAccountId":2,"amountPaise":200}` | `200 OK` with `{"sourceAccountId":1,"destinationAccountId":2,"amountPaise":200,"sourceBalancePaise":300,"destinationBalancePaise":200}` |

Deposits and transfers require one `Idempotency-Key` header matching `[A-Za-z0-9_-]{1,128}`. Keys are case-sensitive and shared across both endpoints. Account creation is independent of this key space and each call creates an account.

Use `application/problem+json` with Spring MVC `ProblemDetail` and a stable `code` field. An insufficient funds response could be `{"type":"about:blank","title":"Conflict","status":409,"detail":"The source account has insufficient funds.","instance":"/transfers","code":"INSUFFICIENT_FUNDS"}`. [Spring MVC error responses](https://docs.spring.io/spring-framework/reference/7.0/web/webmvc/mvc-ann-rest-exceptions.html)

| Status | Conditions |
| --- | --- |
| `400 Bad Request` | `INVALID_REQUEST` for malformed input, invalid IDs or amounts, self-transfer, or a missing or invalid idempotency key |
| `404 Not Found` | `ACCOUNT_NOT_FOUND` if an account required by the operation is missing |
| `409 Conflict` | `INSUFFICIENT_FUNDS`, `BALANCE_LIMIT_EXCEEDED`, or `IDEMPOTENCY_KEY_CONFLICT` |
| `503 Service Unavailable` | `WALLET_BUSY` if database lock contention exceeds the limit or the database aborts a transaction as a deadlock victim. Retry with the same key. |
| `500 Internal Server Error` | `INTERNAL_ERROR` with a generic detail for an unexpected failure |

### Transactions and locking

- Account creation uses one write transaction. A balance endpoint performs a read-only lookup at `READ COMMITTED` and returns the committed balance at the time of that query.
- Each deposit or transfer uses one service-owned write transaction at `READ COMMITTED`. Claim the idempotency key first, then query each affected account by ID using `PESSIMISTIC_WRITE`. A deposit locks its sole account. A transfer makes two separate locking queries in ascending account ID order, regardless of the direction of the transfer. [Spring Data JPA locking](https://docs.spring.io/spring-data/jpa/reference/4.0/jpa/locking.html), [H2 locking reads](https://h2database.com/html/commands.html#select)
- Make decisions from the locked rows. Check source funds before subtraction and calculate credits with `Math.addExact` to detect overflow. Calculate the new balances before changing either entity. Commit the debit, credit, and recorded outcome together. An exception that aborts the transaction rolls back the whole operation.
- Writers that touch the same account serialize and use the latest committed balance, preventing lost updates and overspending. For opposing transfers between IDs 1 and 2, both request ID 1 first, so the waiting transaction holds neither account. An ascending order rules out cycles among account-row locks, and claiming keys before accounts keeps those two lock types consistently ordered. A bounded lock wait still handles contention.

### Idempotency

1. Validate input before starting the write transaction. Inside it, explicitly `persist` and `flush` a new `wallet_request` row before locking accounts. The primary key arbitrates concurrent claims. Store the operation and validated fields directly so whitespace or field order in JSON has no effect on comparisons.
2. The successful claimant executes the operation and records its outcome. Store the balance snapshot for success. Record missing accounts, insufficient funds, and balance limit refusals as outcomes so the same request gives the same result after balances change. Build these results inside the transaction and map them to HTTP after commit.
3. A competing insert can proceed if the first claimant rolls back. If the first claimant commits, handle only the duplicate-key error from the claim as a replay candidate. Let the failed transaction roll back, then read the committed row in a fresh read-only transaction. With identical fields, return the stored outcome and original balance snapshot. With any changed field or operation, return `409 IDEMPOTENCY_KEY_CONFLICT`. The replay path leaves account rows untouched. Use a `TransactionTemplate` to make the write attempt and subsequent read boundaries explicit. [H2 concurrent statement handling](https://github.com/h2database/h2database/blob/version-2.4.240/h2/src/main/org/h2/command/Command.java#L278-L362), [Spring transaction templates](https://docs.spring.io/spring-framework/reference/7.0/data-access/transaction/programmatic.html)
4. If the write transaction times out or aborts, its balance changes and claim roll back together. If the commit succeeds but the client loses the response, retrying with the same key replays the outcome. Use a fresh key for a new operation, including a new attempt after a recorded business refusal. Retain keys for the lifetime of the demo database.

## Planned implementation and verification

1. **Build baseline and storage.** Verify the Maven Wrapper, the generated test, and one-command startup. Add the schema and both H2 configurations.
2. **Core API.** Implement account creation, balance reads, deposits, and transfers with checked arithmetic and row locks. Use HTTP integration tests against in-memory H2 for the happy path, a transfer using the full balance, and a refused transfer that leaves both balances intact. Cover missing accounts, invalid amounts, self-transfers, and overflow. Verify the transaction rolls back on an unexpected failure.
3. **Idempotency.** Test deposit and transfer replays after intervening writes, conflicting keys including across endpoints, and replay of a refusal after funding the account. Force overlapping identical and conflicting claims, including a case where the first claimant rolls back and a subsequent claim succeeds. Assert exact outcomes and balances.
4. **Concurrency and persistence.** Start workers together with a barrier, use independent transactions with committed fixtures, and bound the wait for completion. For example, race ten distinct-key transfers of 30 paise from one account starting at 100 paise. Expect three successes, seven refusals, 10 paise left in the source, and 90 paise credited to the destinations. Also race opposing transfers and deposits against transfers. Assert exact final balances and verify that the total equals the opening total plus successful deposits. Restart with the same temporary file database and verify balances and key replay survive.
5. **Submission.** Verify Swagger UI and the generated OpenAPI contract, run the full suite, update this README with the results, and review the files for secrets, employer code, and local database files before preparing the public repository.

Prefer the two tables and one SQL schema for this assignment. A separate ledger, a key cleanup job, or a migration framework would expand scope without helping verify the required invariants. Keep the concurrent tests independent of test-managed rollback transactions so every worker sees its fixtures and exercises the real commit path.

## One production change

Move from embedded H2 to PostgreSQL so multiple application instances can use the same database. Re-run the locking, uniqueness, and rollback integration tests against PostgreSQL before relying on the same transaction behavior there.
