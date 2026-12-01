package com.tools0.zer0;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tools0.config.Tools0Properties;
import org.junit.jupiter.api.Test;

/** Hosted mode does not start without Zer0; local development may, with nobody able to sign in. */
class Zer0StartupTest {

    private static final Zer0Properties NONE = new Zer0Properties("", "", "", "", "");
    private static final Zer0Properties FULL = new Zer0Properties("https://zer0.example", "tools0", "s", "", "");

    private static Tools0Properties props(String publicUrl, Tools0Properties.Slack slack) {
        return new Tools0Properties(null, null, null, slack, null, null, "", publicUrl);
    }

    @Test
    void hostedModeRefusesToStartWithoutTheZer0Settings() {
        for (Tools0Properties hosted : new Tools0Properties[] {
                props("https://tools0.example", new Tools0Properties.Slack("", "")),
                props("http://localhost:8080", new Tools0Properties.Slack("", "", "id", "secret", "sign")),
                props("http://localhost:8080", new Tools0Properties.Slack("xoxb", "", "", "", "sign", "http", 0))}) {
            assertThat(hosted.hosted()).isTrue();
            assertThatThrownBy(() -> new Zer0Startup(NONE, hosted).check()).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("TOOLS0_ZER0_ISSUER").hasMessageContaining("TOOLS0_ZER0_CLIENT_SECRET");
            assertThatThrownBy(() -> new Zer0Startup(new Zer0Properties("https://zer0.example", "tools0", "", "", ""),
                    hosted).check()).hasMessageContaining("TOOLS0_ZER0_CLIENT_SECRET")
                    .hasMessageNotContaining("TOOLS0_ZER0_ISSUER,");
            assertThatCode(() -> new Zer0Startup(FULL, hosted).check()).doesNotThrowAnyException();
        }
    }

    @Test
    void localDevelopmentStartsWithoutZer0() {
        Tools0Properties local = props("http://localhost:8080", new Tools0Properties.Slack("", ""));
        assertThat(local.hosted()).isFalse();
        assertThatCode(() -> new Zer0Startup(NONE, local).check()).doesNotThrowAnyException();
    }
}
