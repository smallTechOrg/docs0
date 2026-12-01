# Zer0 identity (contract v1, agent side)

Zer0 is the identity hub: it signs people in with Google, keeps tenants, members and per-agent roles, and signs
tokens. tools0 implements the **agent side** of the Zer0 identity contract v1 exactly: claim names, header,
endpoints and semantics are the contract's. tools0 never stores Zer0's data; it verifies the claims and decides
itself.

Everything here is off while `TOOLS0_ZER0_ISSUER` is unset: no identity checks, today's admin sign-in.

## Settings

| Variable | Kind | Meaning |
|---|---|---|
| `TOOLS0_ZER0_ISSUER` | variable | Zer0's public base URL, the `iss` of its tokens. Discovery at `{iss}/.well-known/openid-configuration`. |
| `TOOLS0_ZER0_CLIENT_ID` | variable | tools0's OIDC client id at Zer0 (normally `tools0`). |
| `TOOLS0_ZER0_CLIENT_SECRET` | **secret** | tools0's OIDC client secret. |
| `TOOLS0_ZER0_TENANT` | variable, optional | A Zer0 tenant slug sent to Zer0 as `tenant=` at sign-in; when set, only that Zer0 tenant may sign in to the admin pages. |
| `TOOLS0_ZER0_TENANT_MAP` | variable, optional | `zer0slug:tools0slug,...` for Zer0 tenants whose slug differs from the tools0 tenant's slug. Unlisted slugs map to the same slug. |
| `TOOLS0_REQUIRE_IDENTITY` | variable | `false` (default): an MCP tool call without `X-Zer0-Identity` runs as before (logged "no identity"). `true`: it is refused. A call **with** the header is always verified. |
| `TOOLS0_LEGACY_LOGIN` | variable | `true` keeps the older admin sign-ins (Sign in with Slack in multi-tenant mode, the operator password over HTTP Basic, loopback access without a password). Blank: `true` while Zer0 sign-in is not configured, `false` once issuer, client id and secret are set. |

Bound in `Zer0Properties` (`tools0.zer0.*`, `application.yml`), kept apart from `Tools0Properties` like
`HostedProperties`.

## Token verification (`Zer0Issuer`, `Zer0Tokens`)

- Discovery is fetched from the issuer and must name the same issuer. Its `jwks_uri` gives the keys, cached for an
  hour. A token whose `kid` is not in the cached JWKS makes tools0 fetch the JWKS once more (at most every 10 s, so
  forged kids cannot make it hammer Zer0), then the key is used or the token refused.
- Accepted: `alg` = `RS256` only, a valid signature, `iss` = the configured issuer (trailing slashes ignored),
  `aud` equal to (or a list containing) the expected audience, `exp` not past and `iat` not in the future with 60 s
  of skew, a non-empty `sub` and a `tenant` that is a slug.
- Identity header: `aud` = `tools0`, `typ` = `zer0-identity`, `exp - iat` ≤ 300 s.
- ID token: `aud` = the client id, `nonce` = the one tools0 sent, `email_verified` not false, `exp - iat` ≤ 10 min.
- Tokens, codes and the client secret are never logged. Logs carry `sub`, `tenant`, tool and decision.

## A. MCP calls (`McpIdentityGate`)

Zer0 keeps sending the per-tenant MCP bearer token (service authentication, unchanged; it pins the tools0
tenant) and adds `X-Zer0-Identity`. On every `tools/call`:

1. No header: allowed as before when `TOOLS0_REQUIRE_IDENTITY=false`; refused when `true`.
2. Header present: verified as above. Then the claim `tenant`, mapped through `TOOLS0_ZER0_TENANT_MAP`, must equal
   the slug of the MCP token's tenant. A person from another tenant, or a tenant tools0 does not know, is refused.
3. Role per tool (`viewer < editor < admin`, the highest role in `roles` counts):
   - `viewer`+: `ask_docs`, `search_docs`, `read_document`, `record_feedback`, `submit_correction`,
     `linear_list_teams`, `trello_list_boards`. Feedback and corrections are code-only calls Zer0 makes for the same
     person, so they need no more than reading.
   - `editor`+: `linear_create_issue`, `trello_create_card` (they create something outside tools0).
4. A refusal is a tool result with `isError: true` and a plain reason ("You don't have access to tools0. Ask a Zer0
   admin."), never a JSON-RPC error. `initialize`, `ping` and `tools/list` are not filtered.

Identity decides **who may use tools0**. Which documents an answer may use is still decided only by the
`audience` the caller sends (spec/mcp.md), exactly as before: an admin identity with no audience still gets
shared knowledge only.

## B. Admin sign-in ("Sign in with Google" via Zer0)

With issuer, client id and secret set, `/admin/login` shows **Sign in with Google** (and, while
`TOOLS0_LEGACY_LOGIN=true`, "Sign in with Slack" in multi-tenant mode and "Operator password" when
`TOOLS0_ADMIN_PASSWORD` is set). A signed-out browser asking for an admin page is sent there.

1. `GET /auth/zer0/login` (`Zer0LoginController`): random `state`, `nonce` and PKCE `code_verifier` (256 bits each)
   are kept in the server-side session with the time; the browser goes to Zer0's `authorization_endpoint` with
   `response_type=code`, `client_id`, `redirect_uri`, `scope=openid email profile`, `state`, `nonce`,
   `code_challenge` (S256), `code_challenge_method=S256` and `tenant` when `TOOLS0_ZER0_TENANT` is set.
2. `GET /auth/zer0/callback`: the pending values are removed whatever happens (single use); the `state` must match
   and be under 10 minutes old (else 400). `error` or no `code`: "cancelled". The code is exchanged at the
   `token_endpoint` (client_secret_basic, `grant_type=authorization_code`, `code`, `redirect_uri`,
   `code_verifier`); a failure is 502. The `id_token` is verified (above, with the nonce); a failure is 400.
3. The claim `tenant` maps to a tools0 tenant (`TOOLS0_ZER0_TENANT_MAP`, else the same slug); none: 403.
   **Admin = Zer0 role `admin` for tools0 in that tenant**; viewer or editor: 403 "You don't have admin access to
   tools0. Ask a Zer0 admin."
4. tools0's own session starts: a new session id, `AdminPrincipal(tenantId, name, email, zer0Subject = sub)` in
   `Zer0AdminSessions`, 8 hours idle, 12 hours absolute. Sign out (`POST /admin/logout`) ends this session only;
   "sign out everywhere" is Zer0's `/logout`. A suspended tenant's admins see only the suspended page.

Roles are checked at sign-in. A role removed in Zer0 takes effect at the next sign-in (at most 12 hours).

**AdminEmails is not used for Zer0 sign-in.** Zer0's tenant owners grant the tools0 `admin` role, which covers
bootstrap; the per-tenant admin email list stays only for Sign in with Slack (legacy). The Model page (which
applies to every tenant) is editable by a Zer0 admin only in a single-company deployment; in multi-tenant mode it
stays operator-only, as for Slack admins.

`AdminGuard` asks `Zer0AdminSessions` first and the existing `AdminAuthenticator` (Slack, operator password,
loopback) only while legacy login is on. `/admin/login`, `/admin/login/slack` and `/admin/login/callback` are
outside the guard when Zer0 sign-in or multi-tenant mode is on; `/auth/zer0/*` is outside `/admin`. In the hosted
pilot the status page `/` needs the same sign-in, and `/health` says only UP.

**Register at Zer0** the redirect URI `<TOOLS0_PUBLIC_URL>/auth/zer0/callback`, for the hosted service
`https://tools0.smalltech.in/auth/zer0/callback` (plus the `run.app` URL if that is used before DNS).

## Tests

`src/test/java/com/tools0/zer0`: a local fake Zer0 (`FakeZer0`: RSA keys generated in the test, discovery, JWKS and
a token endpoint that checks client_secret_basic, the redirect URI and the PKCE verifier on a loopback HTTP
server). Covered: valid token; wrong `aud`; wrong `iss`; expired (and 60 s skew); bad signature; unknown `kid`
(refetch once, rate limited); wrong `typ`; wrong `tenant` and a tenant different from the MCP token's; missing
role; viewer vs editor; header missing with REQUIRE_IDENTITY false and true; audience filtering unchanged; and for
the sign-in: authorize parameters, state mismatch/missing/reuse, nonce mismatch, PKCE (a code bound to another
challenge fails), code exchange failure, cancel, wrong aud/iss/expired/forged ID token, non-admin roles, unknown
tenant, legacy login on and off.

Not verified against the real Zer0 (it is being built in parallel): the exact error bodies of its token endpoint,
and whether it sends `aud` as a string or a list (both are accepted).
