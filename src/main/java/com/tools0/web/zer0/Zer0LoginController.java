package com.tools0.web.zer0;

import com.tools0.config.Tools0Properties;
import com.tools0.tenant.Tenant;
import com.tools0.tenant.TenantService;
import com.tools0.web.IpRateLimiter;
import com.tools0.web.admin.AdminGuard;
import com.tools0.web.admin.AdminPrincipal;
import com.tools0.web.admin.Zer0AdminSessions;
import com.tools0.web.slack.SlackInstallController;
import com.tools0.zer0.Zer0Issuer;
import com.tools0.zer0.Zer0Properties;
import com.tools0.zer0.Zer0Tokens;
import com.tools0.zer0.Zer0Tokens.Identity;
import com.tools0.zer0.Zer0Tokens.Role;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.view.RedirectView;

/**
 * "Sign in with Google" for the admin pages, through Zer0 (contract B): OIDC authorization code with PKCE (S256),
 * state and nonce, the code exchanged at Zer0's token endpoint, the ID token verified, then tools0's own session.
 * Admin means Zer0 gave the person the role {@code admin} for tools0 in the tenant that maps to a tools0 tenant.
 * This is the only admin sign-in; the sign-in page and sign-out live here too.
 */
@Controller
public class Zer0LoginController {

    public static final String CALLBACK_PATH = "/auth/zer0/callback";
    static final String PENDING_ATTRIBUTE = "tools0.zer0Login";
    static final Duration LOGIN_LIFETIME = Duration.ofMinutes(10);
    private static final String AGAIN = "/auth/zer0/login";
    private static final String AGAIN_TEXT = "Sign in with Google";

    private static final Logger log = LoggerFactory.getLogger(Zer0LoginController.class);

    /** What this browser was sent to Zer0 with. Server-side, in the session. */
    record PendingLogin(String state, String nonce, String codeVerifier, Instant created) {}

    private final Tools0Properties props;
    private final Zer0Properties zer0;
    private final Zer0Issuer issuer;
    private final Zer0Tokens tokens;
    private final TenantService tenants;
    private final Zer0AdminSessions sessions;
    private final Clock clock;
    private final IpRateLimiter limiter;

    public Zer0LoginController(Tools0Properties props, Zer0Properties zer0, Zer0Issuer issuer, Zer0Tokens tokens,
            TenantService tenants, Zer0AdminSessions sessions, Clock clock, IpRateLimiter limiter) {
        this.props = props;
        this.zer0 = zer0;
        this.issuer = issuer;
        this.tokens = tokens;
        this.tenants = tenants;
        this.sessions = sessions;
        this.clock = clock;
        this.limiter = limiter;
    }

    /** The redirect URI registered at Zer0 for this deployment. */
    String redirectUri() {
        return props.publicBaseUrl() + CALLBACK_PATH;
    }

    /** The sign-in page: "Sign in with Google" via Zer0, nothing else. */
    @GetMapping("/admin/login")
    public Object page() {
        return zer0.webSignIn() ? new ModelAndView("login") : notEnabled();
    }

    /** Signs out. A POST under /admin, so the guard has already checked the CSRF token. */
    @PostMapping("/admin/logout")
    public RedirectView logout(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        return new RedirectView("/", true);
    }

    @GetMapping("/auth/zer0/login")
    public Object login(HttpServletRequest request) {
        if (!zer0.webSignIn()) {
            return notEnabled();
        }
        if (!limiter.allow(request)) {
            return SlackInstallController.tooMany();
        }
        String authorize;
        try {
            authorize = issuer.discovery().authorizationEndpoint();
        } catch (IOException e) {
            log.warn("Zer0 sign-in: discovery failed: {}", e.getMessage());
            authorize = null;
        }
        if (authorize == null) {
            return page(HttpStatus.BAD_GATEWAY, "Sign-in is unavailable",
                    "tools0 could not reach Zer0 to sign you in. Try again in a minute.");
        }
        PendingLogin pending = new PendingLogin(AdminGuard.randomToken(), AdminGuard.randomToken(),
                AdminGuard.randomToken(), clock.instant());
        request.getSession().setAttribute(PENDING_ATTRIBUTE, pending);
        Map<String, String> params = new LinkedHashMap<>();
        params.put("response_type", "code");
        params.put("client_id", zer0.clientId().strip());
        params.put("redirect_uri", redirectUri());
        params.put("scope", "openid email profile");
        params.put("state", pending.state());
        params.put("nonce", pending.nonce());
        params.put("code_challenge", challenge(pending.codeVerifier()));
        params.put("code_challenge_method", "S256");
        if (zer0.tenant() != null && !zer0.tenant().isBlank()) {
            params.put("tenant", zer0.tenant().strip());
        }
        String query = params.entrySet().stream()
                .map(e -> encode(e.getKey()) + "=" + encode(e.getValue())).collect(Collectors.joining("&"));
        RedirectView view = new RedirectView(authorize + (authorize.contains("?") ? "&" : "?") + query);
        view.setExpandUriTemplateVariables(false);
        view.setExposeModelAttributes(false);
        return view;
    }

    @GetMapping(CALLBACK_PATH)
    public Object callback(HttpServletRequest request, @RequestParam(name = "state", required = false) String state,
            @RequestParam(name = "code", required = false) String code,
            @RequestParam(name = "error", required = false) String error) {
        if (!zer0.webSignIn()) {
            return notEnabled();
        }
        if (!limiter.allow(request)) {
            return SlackInstallController.tooMany();
        }
        // The state, nonce and verifier are good for one callback only, whatever the outcome.
        HttpSession session = request.getSession(false);
        Object expected = session == null ? null : session.getAttribute(PENDING_ATTRIBUTE);
        if (session != null) {
            session.removeAttribute(PENDING_ATTRIBUTE);
        }
        if (!(expected instanceof PendingLogin pending) || !AdminGuard.sameValue(pending.state(), state)
                || pending.created().plus(LOGIN_LIFETIME).isBefore(clock.instant())) {
            return page(HttpStatus.BAD_REQUEST, "That sign-in link has expired",
                    "The sign-in link expired or was already used.");
        }
        if (error != null || code == null || code.isBlank()) {
            return page(HttpStatus.OK, "Sign-in cancelled", "Sign-in was cancelled. Nothing changed.");
        }
        String idToken;
        try {
            idToken = issuer.exchangeCode(code, redirectUri(), pending.codeVerifier());
        } catch (IOException | RuntimeException e) {
            log.warn("Zer0 sign-in: code exchange failed: {}",
                    e instanceof IOException ? e.getMessage() : e.getClass().getSimpleName());
            return page(HttpStatus.BAD_GATEWAY, "Sign-in did not finish", "Sign-in did not complete. Try again.");
        }
        Identity who;
        try {
            who = tokens.verifyIdToken(idToken, pending.nonce());
        } catch (Zer0Tokens.Invalid e) {
            log.warn("Zer0 sign-in: ID token refused: {}", e.getMessage());
            return page(HttpStatus.BAD_REQUEST, "Sign-in did not finish",
                    "Your sign-in could not be checked. Try again.");
        }
        if (zer0.tenant() != null && !zer0.tenant().isBlank() && !zer0.tenant().strip().equals(who.tenant())) {
            log.info("Zer0 sign-in denied: sub={} tenant={} reason=not the configured tenant", who.sub(), who.tenant());
            return page(HttpStatus.FORBIDDEN, "Not this company",
                    "You signed in for another company than the one this tools0 serves.");
        }
        Optional<Tenant> tenant = tenants.findBySlug(zer0.tools0Slug(who.tenant()));
        if (tenant.isEmpty()) {
            log.info("Zer0 sign-in denied: sub={} tenant={} reason=no tools0 tenant", who.sub(), who.tenant());
            return page(HttpStatus.FORBIDDEN, "tools0 is not set up for your company",
                    "This tools0 does not serve your company yet.");
        }
        if (!who.atLeast(Role.ADMIN)) {
            log.info("Zer0 sign-in denied: sub={} tenant={} reason=not admin", who.sub(), who.tenant());
            return page(HttpStatus.FORBIDDEN, "You are not a tools0 admin",
                    "You don't have admin access to tools0. Ask a Zer0 admin.");
        }
        // A new session id at the moment of sign-in, so a session id planted beforehand is worthless.
        session = request.getSession(true);
        request.changeSessionId();
        String name = who.name() != null && !who.name().isBlank() ? who.name()
                : who.email() != null ? who.email() : "admin";
        sessions.signIn(session, AdminPrincipal.zer0(tenant.get().id(), name, who.email(), who.sub()));
        log.info("Zer0 sign-in: sub={} tenant={} tools0 tenant={}", who.sub(), who.tenant(), tenant.get().id());
        return new RedirectView(props.multiTenant() ? "/admin/start" : "/admin", true);
    }

    /** PKCE S256: base64url(SHA-256(verifier)) without padding. */
    static String challenge(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String encode(String value) {
        return java.net.URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static ModelAndView notEnabled() {
        return SlackInstallController.page(HttpStatus.NOT_FOUND, false, "Sign in with Google is not enabled",
                "This tools0 is not connected to Zer0, so nobody can sign in.",
                "Set TOOLS0_ZER0_ISSUER, TOOLS0_ZER0_CLIENT_ID and TOOLS0_ZER0_CLIENT_SECRET.", null, null);
    }

    private static ModelAndView page(HttpStatus status, String title, String message) {
        return SlackInstallController.page(status, false, title, message, null, AGAIN, AGAIN_TEXT);
    }
}
