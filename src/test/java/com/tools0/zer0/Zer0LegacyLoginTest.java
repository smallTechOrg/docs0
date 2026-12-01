package com.tools0.zer0;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestPropertySource;

/** TOOLS0_LEGACY_LOGIN=true next to Zer0 sign-in: the operator password stays as a break-glass way in. */
@TestPropertySource(properties = "tools0.zer0.legacy-login=true")
class Zer0LegacyLoginTest extends Zer0Test {

    private static final String BASIC = "Basic "
            + Base64.getEncoder().encodeToString("admin:operator-pw".getBytes(StandardCharsets.UTF_8));

    @Test
    void theLoginPageOffersGoogleAndThePassword() throws Exception {
        String page = mvc.perform(get("/admin/login")).andReturn().getResponse().getContentAsString();
        assertThat(page).contains("Sign in with Google", "Operator password").doesNotContain("Sign in with Slack");
    }

    @Test
    void aBrowserWithoutCredentialsIsSentToTheLoginPageAndThePasswordStillWorks() throws Exception {
        assertThat(mvc.perform(get("/admin/sources").accept("text/html")).andReturn().getResponse()
                .getRedirectedUrl()).isEqualTo("/admin/login");
        MockHttpServletResponse challenge = mvc.perform(get("/admin").param("login", "password").accept("text/html"))
                .andReturn().getResponse();
        assertThat(challenge.getStatus()).isEqualTo(401);
        assertThat(challenge.getHeader("WWW-Authenticate")).startsWith("Basic");
        assertThat(mvc.perform(get("/admin/sources").header("Authorization", BASIC)).andReturn().getResponse()
                .getStatus()).isEqualTo(200);
        assertThat(mvc.perform(get("/admin/sources").header("Authorization", "Basic d3Jvbmc6d3Jvbmc="))
                .andReturn().getResponse().getStatus()).isEqualTo(401);
    }
}
