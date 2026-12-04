CREATE TABLE IF NOT EXISTS wallet_account (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    balance_paise BIGINT DEFAULT 0 NOT NULL,
    CONSTRAINT wallet_account_nonnegative_balance CHECK (balance_paise >= 0)
);
