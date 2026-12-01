package com.tools0.web.admin;

import com.tools0.tenant.TenantService;
import com.tools0.zer0.Zer0Properties;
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
 * tools0's own admin session after "Sign in with Google" via Zer0 (contract B). The sign-in itself is in
 * {@code Zer0LoginController}; this holds the result: one {@link AdminPrincipal} for one tenant, ending 8 hours idle
 * or 12 hours after sign-in, or at sign-out. Roles are checked at sign-in; a role removed in Zer0 takes effect at the
 * next sign-in.
 *
 * <p>{@link AdminGuard} asks this first. Whether the older sign-ins (Slack, the operator password, this machine)
 * still apply is TOOLS0_LEGACY_LOGIN.
 */
@Component
public class Zer0AdminSessions {

    static final String SESSION_ATTRIBUTE = "tools0.zer0Admin";
    private static final String SIGNED_IN_AT = "tools0.zer0AdminSince";
    private static final String SUSPENDED_ATTRIBUTE = "tools0.zer0Suspended";
    public static final Duration IDLE_TIMEOUT = Duration.ofHours(8);
    static final Duration ABSOLUTE_LIFETIME = Duration.ofHours(12);
    /** Asking for the break-glass password login from the sign-in page: {@code /admin?login=password}. */
    static final String PASSWORD_LOGIN_PARAM = "login";

    private final Zer0Properties zer0;
    private final TenantService tenants;
    private final Clock clock;

    public Zer0AdminSessions(Zer0Properties zer0, TenantService tenants, Clock clock) {
        this.zer0 = zer0;
        this.tenants = tenants;
        this.clock = clock;
    }

    /** Starts the signed-in state on a session whose id was just renewed. */
    public void signIn(HttpSession session, AdminPrincipal principal) {
        session.setMaxInactiveInterval((int) IDLE_TIMEOUT.toSeconds());
        session.setAttribute(SESSION_ATTRIBUTE, principal);
        session.setAttribute(SIGNED_IN_AT, clock.instant());
    }

    /** Zer0 sign-in is configured. */
    public boolean enabled() {
        return zer0.webSignIn();
    }

    /** The older sign-ins still apply (always, while Zer0 sign-in is off). */
    public boolean legacyAllowed() {
        return !enabled() || zer0.legacyLoginEnabled();
    }

    /** The principal of a live Zer0 session, if this request has one. */
    public Optional<AdminPrincipal> authenticate(HttpServletRequest request) {
        if (!enabled()) {
            return Optional.empty();
        }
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

    /**
     * True when a refused request should get the Zer0 answer (the sign-in page) rather than the older sign-in's
     * answer: always without legacy login; with it, unless the request carries credentials or asked for the password.
     */
    public boolean handlesDenial(HttpServletRequest request) {
        if (!enabled()) {
            return false;
        }
        if (request.getAttribute(SUSPENDED_ATTRIBUTE) != null || !legacyAllowed()) {
            return true;
        }
        return request.getHeader("Authorization") == null
                && !"password".equals(request.getParameter(PASSWORD_LOGIN_PARAM));
    }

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
