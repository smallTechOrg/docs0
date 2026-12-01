package com.tools0.web.admin;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.time.Instant;
import org.springframework.mock.web.MockHttpSession;

/**
 * Admin sessions for tests. The only way into the admin pages is a Zer0 session ({@link Zer0AdminSessions}); the real
 * sign-in is covered by {@code Zer0SignInTest} against a fake Zer0. Other tests start from a session that the sign-in
 * would have produced, through these helpers or {@link AutoAdminSignIn}.
 */
public final class TestAdmin {

    /** A request carrying this header is left signed out by {@link AutoAdminSignIn}. */
    public static final String ANONYMOUS = "X-Test-Anonymous";

    private TestAdmin() {}

    /** The principal a Zer0 sign-in of the tenant's test admin produces. */
    public static AdminPrincipal principal(long tenantId) {
        return AdminPrincipal.zer0(tenantId, "test-admin-" + tenantId, "admin-" + tenantId + "@example.test",
                "test-" + tenantId);
    }

    /** Puts a fresh Zer0 admin session for the tenant on this session, signed in at {@code now}. */
    public static void signIn(HttpSession session, long tenantId, Instant now) {
        session.setAttribute(Zer0AdminSessions.SESSION_ATTRIBUTE, principal(tenantId));
        session.setAttribute(Zer0AdminSessions.SIGNED_IN_AT, now);
    }

    /** A new browser session signed in as the tenant's admin. */
    public static MockHttpSession session(long tenantId) {
        MockHttpSession session = new MockHttpSession();
        signIn(session, tenantId, Instant.now());
        return session;
    }

    /** True when this session already holds an admin sign-in. */
    public static boolean signedIn(HttpSession session) {
        return session.getAttribute(Zer0AdminSessions.SESSION_ATTRIBUTE) != null;
    }

    static boolean anonymous(HttpServletRequest request) {
        return request.getHeader(ANONYMOUS) != null;
    }
}
