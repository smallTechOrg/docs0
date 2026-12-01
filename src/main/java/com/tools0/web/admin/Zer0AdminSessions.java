package com.tools0.web.admin;

import com.tools0.tenant.TenantService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * tools0's own admin session after "Sign in with Google" via Zer0 (contract B), the only admin sign-in. The sign-in
 * itself is in {@code Zer0LoginController}; this holds the result: one {@link AdminPrincipal} for one tenant, ending 8
 * hours idle or 12 hours after sign-in, or at sign-out. Roles are checked at sign-in; a role removed in Zer0 takes
 * effect at the next sign-in.
 */
@Component
public class Zer0AdminSessions {

    static final String SESSION_ATTRIBUTE = "tools0.zer0Admin";
    static final String SIGNED_IN_AT = "tools0.zer0AdminSince";
    private static final String SUSPENDED_ATTRIBUTE = "tools0.zer0Suspended";
    public static final Duration IDLE_TIMEOUT = Duration.ofHours(8);
    static final Duration ABSOLUTE_LIFETIME = Duration.ofHours(12);

    private final TenantService tenants;
    private final Clock clock;

    public Zer0AdminSessions(TenantService tenants, Clock clock) {
        this.tenants = tenants;
        this.clock = clock;
    }

    /** Starts the signed-in state on a session whose id was just renewed. */
    public void signIn(HttpSession session, AdminPrincipal principal) {
        session.setMaxInactiveInterval((int) IDLE_TIMEOUT.toSeconds());
        session.setAttribute(SESSION_ATTRIBUTE, principal);
        session.setAttribute(SIGNED_IN_AT, clock.instant());
    }

    /** The principal of a live Zer0 session, if this request has one. */
    public Optional<AdminPrincipal> authenticate(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null || !(session.getAttribute(SESSION_ATTRIBUTE) instanceof AdminPrincipal principal)) {
            return Optional.empty();
        }
        Instant since = session.getAttribute(SIGNED_IN_AT) instanceof Instant i ? i : null;
        if (since == null || since.plus(ABSOLUTE_LIFETIME).isBefore(clock.instant())) {
            session.invalidate();
            return Optional.empty();
        }
        if (tenants.isActive(principal.tenantId())) {
            return Optional.of(principal);
        }
        String path = request.getRequestURI();
        if ("/admin/suspended".equals(path) || "/admin/logout".equals(path)) {
            return Optional.of(principal);
        }
        request.setAttribute(SUSPENDED_ATTRIBUTE, Boolean.TRUE);
        return Optional.empty();
    }

    /** A browser is sent to the sign-in page (or the suspended page); anything else gets 401 (or 403). */
    public void deny(HttpServletRequest request, HttpServletResponse response) throws IOException {
        boolean browser = "GET".equals(request.getMethod()) && wantsHtml(request);
        if (request.getAttribute(SUSPENDED_ATTRIBUTE) != null) {
            if (browser) {
                response.sendRedirect("/admin/suspended");
            } else {
                response.sendError(HttpServletResponse.SC_FORBIDDEN);
            }
        } else if (browser) {
            response.sendRedirect("/admin/login");
        } else {
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
        }
    }

    private static boolean wantsHtml(HttpServletRequest request) {
        String accept = request.getHeader("Accept");
        return accept != null && accept.contains("text/html");
    }
}
