package com.tools0.zer0;

import com.tools0.config.Tools0Properties;
import jakarta.annotation.PostConstruct;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Checks the Zer0 settings at start-up. Zer0 is the only way into the admin pages and every MCP tool call needs a Zer0
 * identity, so hosted mode ({@link Tools0Properties#hosted()}) refuses to start without the issuer, client id and
 * client secret. Local development may run without them; then nobody can sign in and every MCP tool call is refused.
 */
@Component
public class Zer0Startup {

    private static final Logger log = LoggerFactory.getLogger(Zer0Startup.class);

    private final Zer0Properties zer0;
    private final Tools0Properties props;

    public Zer0Startup(Zer0Properties zer0, Tools0Properties props) {
        this.zer0 = zer0;
        this.props = props;
    }

    @PostConstruct
    public void check() {
        List<String> missing = missing(zer0);
        if (!missing.isEmpty()) {
            if (props.hosted()) {
                throw new IllegalStateException("tools0 is hosted (" + props.publicBaseUrl() + ") but Zer0 is not "
                        + "configured: set " + String.join(", ", missing) + ". Zer0 is the only admin sign-in and "
                        + "every MCP tool call needs a Zer0 identity.");
            }
            log.warn("Zer0 is not configured ({} unset): nobody can sign in to the admin pages and every MCP tool "
                    + "call is refused. Fine for local development only.", String.join(", ", missing));
            return;
        }
        log.info("Zer0 identity: issuer={} (Google via Zer0 is the only admin sign-in; MCP tool calls need "
                + "X-Zer0-Identity)", zer0.issuerUrl());
        if (!props.publicUrlIsHttps()) {
            log.warn("TOOLS0_PUBLIC_URL is not https; register {}/auth/zer0/callback at Zer0 exactly as written",
                    props.publicBaseUrl());
        }
    }

    /** The Zer0 settings that are not set, by environment variable name. */
    static List<String> missing(Zer0Properties zer0) {
        List<String> missing = new ArrayList<>();
        if (!zer0.enabled()) {
            missing.add("TOOLS0_ZER0_ISSUER");
        }
        if (zer0.clientId() == null || zer0.clientId().isBlank()) {
            missing.add("TOOLS0_ZER0_CLIENT_ID");
        }
        if (zer0.clientSecret() == null || zer0.clientSecret().isBlank()) {
            missing.add("TOOLS0_ZER0_CLIENT_SECRET");
        }
        return missing;
    }
}
