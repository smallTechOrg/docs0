-- Tokens other agents (Zer0) use to call docs0's MCP server. Only a SHA-256 hash of each token is stored; the
-- token itself is shown once, when it is created. Each token belongs to one tenant.
CREATE TABLE mcp_token (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     BIGINT      NOT NULL REFERENCES tenant (id) ON DELETE CASCADE,
    name          TEXT        NOT NULL,
    token_hash    TEXT        NOT NULL UNIQUE,
    token_hint    TEXT        NOT NULL,
    created_by    TEXT,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_used_at  TIMESTAMPTZ,
    revoked_at    TIMESTAMPTZ
);
CREATE INDEX mcp_token_tenant ON mcp_token (tenant_id);
