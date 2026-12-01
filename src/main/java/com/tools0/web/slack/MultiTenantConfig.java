package com.tools0.web.slack;

import com.tools0.config.Tools0Properties;
import jakarta.servlet.SessionCookieConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.web.servlet.ServletContextInitializer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;

/** Start-up checks for multi-tenant mode, and the admin session cookie settings. */
@Configuration
public class MultiTenantConfig {

    private static final Logger log = LoggerFactory.getLogger(MultiTenantConfig.class);

    private final Tools0Properties props;

    public MultiTenantConfig(Tools0Properties props) {
        this.props = props;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void announce() {
        if (!props.multiTenant()) {
            return;
        }
        log.info("Multi-tenant mode: companies install tools0 with Add to Slack; Slack events arrive over HTTP");
        if (!props.publicUrlIsHttps()) {
            log.warn("TOOLS0_PUBLIC_URL is not an https URL. Slack requires https for events, interactivity and "
                    + "install redirects, so Add to Slack will not work until it is.");
        }
    }

    /** Admin sessions (Zer0 sign-in): HttpOnly, SameSite=Lax, Secure when the public URL is https. */
    @Bean
    ServletContextInitializer adminSessionCookie() {
        return servletContext -> configure(servletContext.getSessionCookieConfig(), props.publicUrlIsHttps());
    }

    static void configure(SessionCookieConfig cookie, boolean secure) {
        cookie.setHttpOnly(true);
        cookie.setSecure(secure);
        cookie.setAttribute("SameSite", "Lax");
    }
}
