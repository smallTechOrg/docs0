-- Which model provider docs0 uses, for the whole deployment. No row (or provider 'anthropic') means the Anthropic
-- settings from the environment. 'openai' means any OpenAI-compatible Chat Completions endpoint. The key is
-- encrypted with DOCS0_ENCRYPTION_KEY. Prices are USD per million tokens and feed the budget.
CREATE TABLE model_provider (
    id                  SMALLINT PRIMARY KEY CHECK (id = 1),
    provider            TEXT NOT NULL CHECK (provider IN ('anthropic', 'openai')),
    base_url            TEXT,
    model               TEXT,
    api_key_encrypted   TEXT,
    input_price_per_mtok  NUMERIC(12, 4) NOT NULL DEFAULT 0,
    output_price_per_mtok NUMERIC(12, 4) NOT NULL DEFAULT 0,
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_by          TEXT
);
