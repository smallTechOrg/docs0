package com.tools0.zer0;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.tools0.web.admin.AdminPrincipal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;

/**
 * Contract B: "Sign in with Google" via Zer0 on the admin pages (authorization code + PKCE S256, state, nonce,
 * code exchange, ID token verification, then tools0's own session), against the local fake Zer0. It is the only admin
 * sign-in: there is no operator password, no Sign in with Slack and no "this machine" shortcut.
 */
class Zer0SignInTest extends Zer0Test {

    static final String CALLBACK = "http://localhost:8080/auth/zer0/callback";

    /** What tools0 sent the browser to Zer0 with. */
    record Started(MockHttpSession session, Map<String, String> params) {}

    private Started start() throws Exception {
        MockHttpSession session = new MockHttpSession();
        MockHttpServletResponse response = mvc.perform(get("/auth/zer0/login").session(session)).andReturn()
                .getResponse();
        assertThat(response.getStatus()).isEqualTo(302);
        URI to = URI.create(response.getRedirectedUrl());
        assertThat(to.getScheme() + "://" + to.getAuthority() + to.getPath()).isEqualTo(ZER0.issuer + "/authorize");
        return new Started(session, FakeZer0.form(to.getRawQuery()));
    }

    /** Zer0 signs the person in and redirects back with a code bound to the PKCE challenge it was given. */
    private MockHttpServletResponse finish(Started started, Map<String, Object> idTokenClaims) throws Exception {
        String code = ZER0.issueCode(ZER0.mint(idTokenClaims), started.params().get("code_challenge"), CALLBACK);
        return mvc.perform(get("/auth/zer0/callback").session(started.session())
                .param("state", started.params().get("state")).param("code", code)).andReturn().getResponse();
    }

    private Map<String, Object> claims(Started started, String tenant, String... roles) {
        return ZER0.idTokenClaims(started.params().get("nonce"), tenant, roles);
    }

    private static AdminPrincipal signedIn(MockHttpSession session) {
        return (AdminPrincipal) session.getAttribute("tools0.zer0Admin");
    }

    @Test
    void theLoginPageOffersGoogleOnly() throws Exception {
        assertThat(mvc.perform(get("/admin/sources").accept("text/html")).andReturn().getResponse()
                .getRedirectedUrl()).isEqualTo("/admin/login");
        String page = mvc.perform(get("/admin/login")).andReturn().getResponse().getContentAsString();
        assertThat(page).contains("Sign in with Google", "/auth/zer0/login")
                .doesNotContain("Operator password", "Sign in with Slack", "Other ways in");
    }

    @Test
    void noOtherCredentialOpensTheAdminPages() throws Exception {
        String basic = "Basic " + Base64.getEncoder().encodeToString("admin:operator-pw".getBytes(StandardCharsets.UTF_8));
        assertThat(mvc.perform(get("/admin/sources").header("Authorization", basic)).andReturn().getResponse()
                .getStatus()).isEqualTo(401);
        assertThat(mvc.perform(get("/").header("Authorization", basic)).andReturn().getResponse().getStatus())
                .isEqualTo(401);
        // A request from this machine, without a session, is not let in either.
        assertThat(mvc.perform(get("/admin/sources").with(r -> {
            r.setRemoteAddr("127.0.0.1");
            return r;
        })).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mvc.perform(get("/admin").param("login", "password").accept("text/html")).andReturn()
                .getResponse().getRedirectedUrl()).isEqualTo("/admin/login");
    }

    @Test
    void theAuthorizeRedirectCarriesClientRedirectScopeStateNonceAndAnS256Challenge() throws Exception {
        Started started = start();
        Map<String, String> p = started.params();
        assertThat(p).containsEntry("response_type", "code").containsEntry("client_id", "tools0")
                .containsEntry("redirect_uri", CALLBACK).containsEntry("scope", "openid email profile")
                .containsEntry("code_challenge_method", "S256");
        assertThat(p.get("state")).hasSizeGreaterThanOrEqualTo(43);
        assertThat(p.get("nonce")).hasSizeGreaterThanOrEqualTo(43).isNotEqualTo(p.get("state"));
        assertThat(p.get("code_challenge")).matches("[A-Za-z0-9_-]{43}");
        // A second start gets fresh values.
        assertThat(start().params().get("state")).isNotEqualTo(p.get("state"));
    }

    @Test
    void aZer0AdminSignsInAndGetsTools0sOwnSession() throws Exception {
        Started started = start();
        String before = started.session().getId();

        MockHttpServletResponse done = finish(started, claims(started, "smalltech-in", "admin"));

        assertThat(done.getStatus()).isEqualTo(302);
        assertThat(done.getRedirectedUrl()).isEqualTo("/admin");
        AdminPrincipal admin = signedIn(started.session());
        assertThat(admin.tenantId()).isEqualTo(tenant.id());
        assertThat(admin.zer0Subject()).isEqualTo("u_8f3a");
        assertThat(admin.email()).isEqualTo("ina@smalltech.in");
        assertThat(started.session().getId()).isNotEqualTo(before);
        assertThat(mvc.perform(get("/admin/sources").session(started.session())).andReturn().getResponse()
                .getStatus()).isEqualTo(200);
        assertThat(mvc.perform(get("/").session(started.session())).andReturn().getResponse().getStatus())
                .isEqualTo(200);

        // The code was exchanged with client_secret_basic, the redirect URI and a verifier matching the challenge.
        assertThat(ZER0.lastTokenAuthorization).startsWith("Basic ");
        assertThat(ZER0.lastTokenForm).containsEntry("grant_type", "authorization_code")
                .containsEntry("redirect_uri", CALLBACK).doesNotContainKey("client_secret");
        assertThat(FakeZer0.s256(ZER0.lastTokenForm.get("code_verifier")))
                .isEqualTo(started.params().get("code_challenge"));
    }

    @Test
    void signingOutEndsTools0sSession() throws Exception {
        Started started = start();
        finish(started, claims(started, "smalltech-in", "admin"));
        String page = mvc.perform(get("/admin/sources").session(started.session())).andReturn().getResponse()
                .getContentAsString();
        assertThat(page).contains("Sign out");
        String csrf = page.replaceAll("(?s).*name=\"_csrf\" value=\"([^\"]+)\".*", "$1");
        mvc.perform(post("/admin/logout").session(started.session()).param("_csrf", csrf));
        assertThat(started.session().isInvalid()).isTrue();
    }

    @Test
    void aStateThatDoesNotMatchIsMissingOrIsReusedSignsNobodyIn() throws Exception {
        assertThat(mvc.perform(get("/auth/zer0/callback").param("state", "x").param("code", "c")).andReturn()
                .getResponse().getStatus()).isEqualTo(400);

        Started wrong = start();
        String code = ZER0.issueCode(ZER0.mint(claims(wrong, "smalltech-in", "admin")),
                wrong.params().get("code_challenge"), CALLBACK);
        assertThat(mvc.perform(get("/auth/zer0/callback").session(wrong.session()).param("state", "other")
                .param("code", code)).andReturn().getResponse().getStatus()).isEqualTo(400);
        assertThat(signedIn(wrong.session())).isNull();

        Started reused = start();
        assertThat(finish(reused, claims(reused, "smalltech-in", "admin")).getStatus()).isEqualTo(302);
        String again = ZER0.issueCode(ZER0.mint(claims(reused, "smalltech-in", "admin")),
                reused.params().get("code_challenge"), CALLBACK);
        assertThat(mvc.perform(get("/auth/zer0/callback").session(reused.session())
                .param("state", reused.params().get("state")).param("code", again)).andReturn().getResponse()
                .getStatus()).isEqualTo(400);
    }

    @Test
    void aNonceThatDoesNotMatchIsRefused() throws Exception {
        Started started = start();
        MockHttpServletResponse done = finish(started, ZER0.idTokenClaims("someone-elses-nonce", "smalltech-in", "admin"));
        assertThat(done.getStatus()).isEqualTo(400);
        assertThat(signedIn(started.session())).isNull();
    }

    @Test
    void theCodeOnlyWorksWithThisBrowsersPkceVerifier() throws Exception {
        // Zer0 bound the code to a challenge tools0 did not make, so tools0's verifier does not match it.
        Started started = start();
        String code = ZER0.issueCode(ZER0.mint(claims(started, "smalltech-in", "admin")),
                FakeZer0.s256("attacker-verifier"), CALLBACK);
        MockHttpServletResponse done = mvc.perform(get("/auth/zer0/callback").session(started.session())
                .param("state", started.params().get("state")).param("code", code)).andReturn().getResponse();
        assertThat(done.getStatus()).isEqualTo(502);
        assertThat(signedIn(started.session())).isNull();
    }

    @Test
    void aFailedCodeExchangeOrACancelSignsNobodyIn() throws Exception {
        Started failing = start();
        ZER0.tokenStatus = 500;
        assertThat(finish(failing, claims(failing, "smalltech-in", "admin")).getStatus()).isEqualTo(502);
        assertThat(signedIn(failing.session())).isNull();
        ZER0.tokenStatus = 0;

        Started cancelled = start();
        MockHttpServletResponse done = mvc.perform(get("/auth/zer0/callback").session(cancelled.session())
                .param("state", cancelled.params().get("state")).param("error", "access_denied")).andReturn()
                .getResponse();
        assertThat(done.getContentAsString()).contains("cancelled");
        assertThat(signedIn(cancelled.session())).isNull();
    }

    @Test
    void anIdTokenThatFailsVerificationIsRefused() throws Exception {
        Started wrongAud = start();
        Map<String, Object> aud = claims(wrongAud, "smalltech-in", "admin");
        aud.put("aud", "sales0");
        assertThat(finish(wrongAud, aud).getStatus()).isEqualTo(400);

        Started wrongIss = start();
        Map<String, Object> iss = claims(wrongIss, "smalltech-in", "admin");
        iss.put("iss", "https://not-zer0.example");
        assertThat(finish(wrongIss, iss).getStatus()).isEqualTo(400);

        Started expired = start();
        Map<String, Object> old = claims(expired, "smalltech-in", "admin");
        old.put("iat", (Long) old.get("iat") - 2000);
        old.put("exp", (Long) old.get("iat") + 600);
        assertThat(finish(expired, old).getStatus()).isEqualTo(400);

        Started forged = start();
        String code = ZER0.issueCode(FakeZer0.mint(claims(forged, "smalltech-in", "admin"), "k1",
                FakeZer0.newKey().getPrivate()), forged.params().get("code_challenge"), CALLBACK);
        assertThat(mvc.perform(get("/auth/zer0/callback").session(forged.session())
                .param("state", forged.params().get("state")).param("code", code)).andReturn().getResponse()
                .getStatus()).isEqualTo(400);

        assertThat(signedIn(wrongAud.session())).isNull();
        assertThat(signedIn(expired.session())).isNull();
        assertThat(signedIn(forged.session())).isNull();
    }

    @Test
    void onlyAZer0AdminForTools0MayEnter() throws Exception {
        for (String role : new String[] {"viewer", "editor"}) {
            Started started = start();
            MockHttpServletResponse done = finish(started, claims(started, "smalltech-in", role));
            assertThat(done.getStatus()).as(role).isEqualTo(403);
            assertThat(done.getContentAsString()).contains("Ask a Zer0 admin");
            assertThat(signedIn(started.session())).isNull();
        }
        Started none = start();
        assertThat(finish(none, claims(none, "smalltech-in")).getStatus()).isEqualTo(403);
    }

    @Test
    void anAdminOfATenantThisTools0DoesNotServeIsRefused() throws Exception {
        Started started = start();
        MockHttpServletResponse done = finish(started, claims(started, "globex", "admin"));
        assertThat(done.getStatus()).isEqualTo(403);
        assertThat(signedIn(started.session())).isNull();
    }

    @Test
    void aSecondTenantsAdminLandsInTheirOwnTenantOnly() throws Exception {
        var acme = tenants.create("acme", "Acme");
        Started started = start();
        assertThat(finish(started, claims(started, "acme", "admin")).getStatus()).isEqualTo(302);
        assertThat(signedIn(started.session()).tenantId()).isEqualTo(acme.id()).isNotEqualTo(tenant.id());
    }

    @Test
    void theSlackSignInPathsAreGone() throws Exception {
        assertThat(mvc.perform(get("/admin/login/slack")).andReturn().getResponse().getStatus()).isIn(401, 404);
        assertThat(mvc.perform(get("/admin/login/callback").param("state", "s").param("code", "c")).andReturn()
                .getResponse().getStatus()).isIn(401, 404);
    }
}
