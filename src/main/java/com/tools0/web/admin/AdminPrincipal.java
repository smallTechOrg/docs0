package com.tools0.web.admin;

/**
 * Who is using the admin pages and which tenant they administer. Established by {@link AdminGuard} through an
 * {@link AdminAuthenticator}; controllers receive it as a method parameter and never look a tenant up themselves.
 *
 * @param slackUserId set when the person signed in with Slack
 * @param zer0Subject set when the person signed in with Google via Zer0 (Zer0's {@code sub})
 */
public record AdminPrincipal(long tenantId, String displayName, String email, String slackUserId,
        String zer0Subject) {

    /** Signed in with Slack. */
    public AdminPrincipal(long tenantId, String displayName, String email, String slackUserId) {
        this(tenantId, displayName, email, slackUserId, null);
    }

    /** A principal that cannot be re-checked against Slack (the operator's password or this machine). */
    public AdminPrincipal(long tenantId, String displayName) {
        this(tenantId, displayName, null, null, null);
    }

    /** Signed in through Zer0 ("Sign in with Google"). */
    public static AdminPrincipal zer0(long tenantId, String displayName, String email, String sub) {
        return new AdminPrincipal(tenantId, displayName, email, null, sub);
    }
}
