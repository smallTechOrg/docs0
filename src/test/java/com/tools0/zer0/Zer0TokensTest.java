package com.tools0.zer0;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tools0.web.slack.MutableClock;
import java.security.KeyPair;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Token verification against a local fake Zer0 (keys generated here, discovery and JWKS over loopback HTTP). */
class Zer0TokensTest {

    final FakeZer0 zer0 = FakeZer0.shared();
    MutableClock clock;
    Zer0Tokens tokens;

    static Zer0Properties props(String issuer, String tenantMap, boolean require, String legacy) {
        return new Zer0Properties(issuer, FakeZer0.CLIENT_ID, FakeZer0.CLIENT_SECRET, "", tenantMap, require, legacy);
    }

    @BeforeEach
    void setUp() {
        zer0.reset();
        clock = new MutableClock();
        tokens = new Zer0Tokens(new Zer0Issuer(props(zer0.issuer, "", false, ""), clock), clock);
    }

    private void refused(String token, String reason) {
        assertThatThrownBy(() -> tokens.verifyIdentity(token)).isInstanceOf(Zer0Tokens.Invalid.class)
                .hasMessage(reason);
    }

    @Test
    void aValidIdentityTokenGivesThePersonTheirTenantAndRoles() throws Exception {
        Map<String, Object> claims = zer0.identityClaims("smalltech", "viewer");
        claims.put("slack_user_id", "U1");

        Zer0Tokens.Identity who = tokens.verifyIdentity(zer0.mint(claims));

        assertThat(who.sub()).isEqualTo("u_8f3a");
        assertThat(who.tenant()).isEqualTo("smalltech");
        assertThat(who.roles()).containsExactly("viewer");
        assertThat(who.slackUserId()).isEqualTo("U1");
        assertThat(who.atLeast(Zer0Tokens.Role.VIEWER)).isTrue();
        assertThat(who.atLeast(Zer0Tokens.Role.EDITOR)).isFalse();
    }

    @Test
    void anIssuerWithATrailingSlashInTheSettingStillMatches() throws Exception {
        Zer0Tokens slash = new Zer0Tokens(new Zer0Issuer(props(zer0.issuer + "/", "", false, ""), clock), clock);
        assertThat(slash.verifyIdentity(zer0.mint(zer0.identityClaims("smalltech", "viewer"))).sub())
                .isEqualTo("u_8f3a");
    }

    @Test
    void wrongAudienceIsRefused() {
        Map<String, Object> claims = zer0.identityClaims("smalltech", "viewer");
        claims.put("aud", "sales0");
        refused(zer0.mint(claims), "wrong aud");
        claims.put("aud", List.of("sales0", "cloud0"));
        refused(zer0.mint(claims), "wrong aud");
    }

    @Test
    void anAudienceListContainingTools0IsAccepted() throws Exception {
        Map<String, Object> claims = zer0.identityClaims("smalltech", "viewer");
        claims.put("aud", List.of("sales0", "tools0"));
        assertThat(tokens.verifyIdentity(zer0.mint(claims)).tenant()).isEqualTo("smalltech");
    }

    @Test
    void wrongIssuerIsRefused() {
        Map<String, Object> claims = zer0.identityClaims("smalltech", "viewer");
        claims.put("iss", "https://evil.example");
        refused(zer0.mint(claims), "wrong iss");
    }

    @Test
    void expiredIsRefusedButSixtySecondsOfSkewAreAllowed() throws Exception {
        String token = zer0.mint(zer0.identityClaims("smalltech", "viewer"));
        clock.advance(Duration.ofSeconds(300 + 50));
        assertThat(tokens.verifyIdentity(token).sub()).isEqualTo("u_8f3a");
        clock.advance(Duration.ofSeconds(20));
        refused(token, "expired");
    }

    @Test
    void aTokenIssuedInTheFutureOrLivingTooLongIsRefused() {
        Map<String, Object> future = zer0.identityClaims("smalltech", "viewer");
        future.put("iat", (Long) future.get("iat") + 120);
        future.put("exp", (Long) future.get("iat") + 300);
        refused(zer0.mint(future), "issued in the future");

        Map<String, Object> longLived = zer0.identityClaims("smalltech", "viewer");
        longLived.put("exp", (Long) longLived.get("iat") + 3600);
        refused(zer0.mint(longLived), "lifetime too long");
    }

    @Test
    void aBadSignatureIsRefused() {
        // Signed by another key under the published kid.
        refused(FakeZer0.mint(zer0.identityClaims("smalltech", "viewer"), "k1", FakeZer0.newKey().getPrivate()),
                "bad signature");
        // A valid token with its payload swapped.
        String good = zer0.mint(zer0.identityClaims("smalltech", "viewer"));
        String other = zer0.mint(zer0.identityClaims("smalltech", "admin"));
        String[] g = good.split("\\.");
        String[] o = other.split("\\.");
        refused(g[0] + "." + o[1] + "." + g[2], "bad signature");
    }

    @Test
    void algNoneAndGarbageAreRefused() {
        String[] parts = zer0.mint(zer0.identityClaims("smalltech", "admin")).split("\\.");
        String none = FakeZer0.b64("{\"alg\":\"none\",\"kid\":\"k1\"}".getBytes()) + "." + parts[1] + ".";
        refused(none, "unsupported alg");
        refused("not-a-jwt", "malformed token");
        refused("", "malformed token");
    }

    @Test
    void wrongTypIsRefused() {
        Map<String, Object> claims = zer0.identityClaims("smalltech", "viewer");
        claims.put("typ", "id_token");
        refused(zer0.mint(claims), "wrong typ");
        claims.remove("typ");
        refused(zer0.mint(claims), "wrong typ");
    }

    @Test
    void aMissingOrMalformedTenantIsRefused() {
        Map<String, Object> claims = zer0.identityClaims("smalltech", "viewer");
        claims.put("tenant", "Not A Slug!");
        refused(zer0.mint(claims), "no valid tenant");
        claims.remove("tenant");
        refused(zer0.mint(claims), "no valid tenant");
    }

    @Test
    void anUnknownKidMakesTheVerifierFetchTheJwksAgainOnce() throws Exception {
        // First use: discovery + JWKS with only k1.
        assertThat(tokens.verifyIdentity(zer0.mint(zer0.identityClaims("smalltech", "viewer"))).sub()).isNotNull();
        int fetches = zer0.jwksFetches.get();

        // Zer0 rotates: k2 appears. A token signed with k2 makes tools0 refetch once and accept it.
        KeyPair k2 = FakeZer0.newKey();
        zer0.publish("k2", k2);
        clock.advance(Duration.ofSeconds(11));
        String rotated = FakeZer0.mint(zer0.identityClaims("smalltech", "viewer"), "k2", k2.getPrivate());
        assertThat(tokens.verifyIdentity(rotated).sub()).isEqualTo("u_8f3a");
        assertThat(zer0.jwksFetches.get()).isEqualTo(fetches + 1);

        // Cached now: no further fetch for k1 or k2.
        tokens.verifyIdentity(rotated);
        tokens.verifyIdentity(zer0.mint(zer0.identityClaims("smalltech", "viewer")));
        assertThat(zer0.jwksFetches.get()).isEqualTo(fetches + 1);

        // A kid Zer0 never published: one refetch, then refused; asking again at once does not refetch.
        clock.advance(Duration.ofSeconds(11));
        String forged = FakeZer0.mint(zer0.identityClaims("smalltech", "viewer"), "k9", FakeZer0.newKey().getPrivate());
        refused(forged, "unknown kid");
        refused(forged, "unknown kid");
        assertThat(zer0.jwksFetches.get()).isEqualTo(fetches + 2);
    }

    @Test
    void theJwksIsFetchedAgainAfterAnHour() throws Exception {
        tokens.verifyIdentity(zer0.mint(zer0.identityClaims("smalltech", "viewer")));
        int fetches = zer0.jwksFetches.get();
        clock.advance(Duration.ofMinutes(61));
        // Mint relative to the moved clock.
        Map<String, Object> claims = zer0.identityClaims("smalltech", "viewer");
        long now = clock.instant().getEpochSecond();
        claims.put("iat", now);
        claims.put("exp", now + 300);
        tokens.verifyIdentity(zer0.mint(claims));
        assertThat(zer0.jwksFetches.get()).isEqualTo(fetches + 1);
    }

    @Test
    void withoutAnIssuerNothingVerifies() {
        Zer0Tokens off = new Zer0Tokens(new Zer0Issuer(props("", "", false, ""), clock), clock);
        assertThatThrownBy(() -> off.verifyIdentity(zer0.mint(zer0.identityClaims("smalltech", "viewer"))))
                .hasMessage("Zer0 is not configured");
    }

    @Test
    void anIdTokenNeedsOurClientIdAndTheNonceWeSent() throws Exception {
        String token = zer0.mint(zer0.idTokenClaims("n-1", "smalltech", "admin"));
        assertThat(tokens.verifyIdToken(token, "n-1").roles()).containsExactly("admin");
        assertThatThrownBy(() -> tokens.verifyIdToken(token, "n-2")).hasMessage("nonce mismatch");

        Map<String, Object> otherClient = zer0.idTokenClaims("n-1", "smalltech", "admin");
        otherClient.put("aud", "sales0");
        assertThatThrownBy(() -> tokens.verifyIdToken(zer0.mint(otherClient), "n-1")).hasMessage("wrong aud");

        Map<String, Object> unverified = zer0.idTokenClaims("n-1", "smalltech", "admin");
        unverified.put("email_verified", false);
        assertThatThrownBy(() -> tokens.verifyIdToken(zer0.mint(unverified), "n-1"))
                .hasMessage("email not verified");
    }

    @Test
    void rolesAreOrderedViewerEditorAdmin() {
        assertThat(Zer0Tokens.Role.highest(List.of("viewer", "admin", "bogus"))).contains(Zer0Tokens.Role.ADMIN);
        assertThat(Zer0Tokens.Role.highest(List.of("bogus"))).isEmpty();
        var editor = new Zer0Tokens.Identity("s", null, null, "t", List.of("editor"), null);
        assertThat(editor.atLeast(Zer0Tokens.Role.VIEWER)).isTrue();
        assertThat(editor.atLeast(Zer0Tokens.Role.EDITOR)).isTrue();
        assertThat(editor.atLeast(Zer0Tokens.Role.ADMIN)).isFalse();
        var nobody = new Zer0Tokens.Identity("s", null, null, "t", List.of(), null);
        assertThat(nobody.atLeast(Zer0Tokens.Role.VIEWER)).isFalse();
    }

    @Test
    void settingsDefaultsAndTenantMap() {
        assertThat(props("", "", false, "").legacyLoginEnabled()).isTrue();
        assertThat(props(zer0.issuer, "", false, "").legacyLoginEnabled()).isFalse();
        assertThat(props(zer0.issuer, "", false, "true").legacyLoginEnabled()).isTrue();
        assertThat(props("", "", false, "false").legacyLoginEnabled()).isFalse();
        Zer0Properties mapped = props(zer0.issuer, "smalltech-in:smalltech, Acme : acme-2,broken", false, "");
        assertThat(mapped.tools0Slug("smalltech-in")).isEqualTo("smalltech");
        assertThat(mapped.tools0Slug("acme")).isEqualTo("acme-2");
        assertThat(mapped.tools0Slug("other")).isEqualTo("other");
    }
}
