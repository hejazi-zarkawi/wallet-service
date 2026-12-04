CREATE TABLE IF NOT EXISTS wallet_account (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    balance_paise BIGINT DEFAULT 0 NOT NULL,
    CONSTRAINT wallet_account_nonnegative_balance CHECK (balance_paise >= 0)
);

CREATE TABLE IF NOT EXISTS wallet_request (
    request_key VARCHAR(128) PRIMARY KEY,
    operation VARCHAR(8) NOT NULL,
    account_id BIGINT NOT NULL CHECK (account_id > 0),
    destination_account_id BIGINT,
    amount_paise BIGINT NOT NULL CHECK (amount_paise > 0),
    account_balance_paise BIGINT CHECK (account_balance_paise >= 0),
    destination_balance_paise BIGINT CHECK (destination_balance_paise >= 0),
    CONSTRAINT wallet_request_operation CHECK (
        (operation = 'DEPOSIT' AND destination_account_id IS NULL)
        OR (operation = 'TRANSFER' AND destination_account_id IS NOT NULL
            AND destination_account_id > 0)
    ),
    CONSTRAINT wallet_request_balances CHECK (
        (account_balance_paise IS NULL AND destination_balance_paise IS NULL)
        OR (account_balance_paise IS NOT NULL AND (
            (operation = 'DEPOSIT' AND destination_balance_paise IS NULL)
            OR (operation = 'TRANSFER' AND destination_balance_paise IS NOT NULL
                AND destination_account_id <> account_id)
        ))
    )
);
