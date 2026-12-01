package com.tools0.zer0;

import com.tools0.config.Tools0Properties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Says at start-up which Zer0 identity settings are in force, and warns about combinations that cannot work. */
@Component
public class Zer0Startup {

    private static final Logger log = LoggerFactory.getLogger(Zer0Startup.class);

    private final Zer0Properties zer0;
    private final Tools0Properties props;

    public Zer0Startup(Zer0Properties zer0, Tools0Properties props) {
        this.zer0 = zer0;
        this.props = props;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void announce() {
        if (!zer0.enabled()) {
            if (zer0.requireIdentity()) {
                log.warn("TOOLS0_REQUIRE_IDENTITY is true but TOOLS0_ZER0_ISSUER is not set: every MCP tool call "
                        + "will be refused");
            }
            return;
        }
        log.info("Zer0 identity: issuer={} require-identity={} web sign-in={} legacy login={}", zer0.issuerUrl(),
                zer0.requireIdentity(), zer0.webSignIn(), zer0.legacyLoginEnabled());
        if (zer0.webSignIn() && !props.publicUrlIsHttps()) {
            log.warn("TOOLS0_PUBLIC_URL is not https; register {}/auth/zer0/callback at Zer0 exactly as written",
                    props.publicBaseUrl());
        }
    }
}
