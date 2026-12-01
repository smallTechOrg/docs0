package com.tools0.web.admin;

import com.tools0.tenant.local.LocalTenantResolver;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.ConfigurableMockMvcBuilder;
import org.springframework.test.web.servlet.setup.MockMvcConfigurer;
import org.springframework.web.context.WebApplicationContext;

/**
 * For the many page tests: every MockMvc request to "/" or "/admin..." whose session has no admin sign-in yet gets
 * the session a Zer0 sign-in of the configured tenant's admin would have produced. Requests with the header
 * {@link TestAdmin#ANONYMOUS} stay signed out, and {@code tools0.test.auto-admin=false} (the Zer0 and multi-tenant
 * tests) turns it off for a whole context.
 */
@TestConfiguration
public class AutoAdminSignIn {

    @Bean
    MockMvcBuilderCustomizer autoAdminSignIn(LocalTenantResolver local, Clock clock,
            @Value("${tools0.test.auto-admin:true}") boolean enabled) {
        return builder -> {
            if (!enabled) {
                return;
            }
            builder.apply(new MockMvcConfigurer() {
                @Override
                public RequestPostProcessor beforeMockMvcCreated(ConfigurableMockMvcBuilder<?> b,
                        WebApplicationContext context) {
                    return request -> {
                        String path = request.getRequestURI();
                        boolean guarded = "/".equals(path) || path.equals("/admin") || path.startsWith("/admin/");
                        if (!guarded || TestAdmin.anonymous(request)) {
                            return request;
                        }
                        HttpSession session = request.getSession(true);
                        if (!TestAdmin.signedIn(session)) {
                            TestAdmin.signIn(session, local.tenant().id(), clock.instant());
                        }
                        return request;
                    };
                }
            });
        };
    }
}
