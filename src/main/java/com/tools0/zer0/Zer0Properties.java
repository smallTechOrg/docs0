package com.tools0.zer0;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Zer0 identity settings (spec/zer0-identity.md). Zer0 is the identity hub: it signs people in with Google and
 * issues signed tokens. tools0 verifies them on MCP calls ({@code X-Zer0-Identity}) and uses them for the admin
 * sign-in ("Sign in with Google" via Zer0).
 *
 * @param issuer          TOOLS0_ZER0_ISSUER: Zer0's public base URL. Unset: everything Zer0 is off (legacy behaviour)
 * @param clientId        TOOLS0_ZER0_CLIENT_ID: tools0's OIDC client id at Zer0 (normally {@code tools0})
 * @param clientSecret    TOOLS0_ZER0_CLIENT_SECRET
 * @param tenant          TOOLS0_ZER0_TENANT: optional Zer0 tenant slug sent as a hint on sign-in; when set, only
 *                        that Zer0 tenant may sign in to the admin pages
 * @param tenantMap       TOOLS0_ZER0_TENANT_MAP: {@code zer0slug:tools0slug,...} for Zer0 tenants whose slug differs
 *                        from the tools0 tenant's slug. Unlisted slugs map to the same slug
 * @param requireIdentity TOOLS0_REQUIRE_IDENTITY: true refuses MCP tool calls without a valid identity header
 * @param legacyLogin     TOOLS0_LEGACY_LOGIN: true keeps the old admin sign-in (Sign in with Slack, the operator
 *                        password, this machine). Blank: true while the issuer is unset, false once it is set
 */
@ConfigurationProperties(prefix = "tools0.zer0")
public record Zer0Properties(String issuer, String clientId, String clientSecret, String tenant, String tenantMap,
        boolean requireIdentity, String legacyLogin) {

    /** The {@code aud} of identity tokens on MCP calls: this agent's name. */
    public static final String AGENT = "tools0";

    /** Zer0 is configured: identity headers can be verified. */
    public boolean enabled() {
        return hasText(issuer);
    }

    /** "Sign in with Google" via Zer0 is offered: issuer, client id and secret are set. */
    public boolean webSignIn() {
        return enabled() && hasText(clientId) && hasText(clientSecret);
    }

    /** The issuer without trailing slashes, as it must appear in {@code iss}. */
    public String issuerUrl() {
        String base = issuer == null ? "" : issuer.strip();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base;
    }

    /** Whether the old admin sign-in stays on. */
    public boolean legacyLoginEnabled() {
        if (hasText(legacyLogin)) {
            return Boolean.parseBoolean(legacyLogin.strip());
        }
        return !webSignIn();
    }

    /** The tools0 tenant slug a Zer0 tenant slug maps to (the same slug unless TOOLS0_ZER0_TENANT_MAP says otherwise). */
    public String tools0Slug(String zer0Tenant) {
        if (zer0Tenant == null) {
            return null;
        }
        String key = zer0Tenant.strip().toLowerCase(Locale.ROOT);
        return tenantMapping().getOrDefault(key, key);
    }

    /** TOOLS0_ZER0_TENANT_MAP parsed; malformed entries are ignored. */
    public Map<String, String> tenantMapping() {
        Map<String, String> out = new LinkedHashMap<>();
        if (tenantMap == null) {
            return out;
        }
        for (String entry : tenantMap.split(",")) {
            int colon = entry.indexOf(':');
            if (colon <= 0 || colon == entry.length() - 1) {
                continue;
            }
            out.put(entry.substring(0, colon).strip().toLowerCase(Locale.ROOT),
                    entry.substring(colon + 1).strip().toLowerCase(Locale.ROOT));
        }
        return out;
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }
}
