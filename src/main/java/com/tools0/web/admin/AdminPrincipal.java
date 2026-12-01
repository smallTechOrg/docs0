package com.tools0.web.admin;

/**
 * Who is using the admin pages and which tenant they administer. Established at "Sign in with Google" via Zer0 and
 * checked by {@link AdminGuard}; controllers receive it as a method parameter and never look a tenant up themselves.
 *
 * @param zer0Subject Zer0's {@code sub} for the person
 */
public record AdminPrincipal(long tenantId, String displayName, String email, String zer0Subject) {

    /** Signed in through Zer0 ("Sign in with Google"). */
    public static AdminPrincipal zer0(long tenantId, String displayName, String email, String sub) {
        return new AdminPrincipal(tenantId, displayName, email, sub);
    }
}
