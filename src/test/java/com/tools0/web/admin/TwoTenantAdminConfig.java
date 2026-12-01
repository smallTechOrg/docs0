package com.tools0.web.admin;

import java.time.Clock;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.ConfigurableMockMvcBuilder;
import org.springframework.test.web.servlet.setup.MockMvcConfigurer;
import org.springframework.web.context.WebApplicationContext;

/**
 * Lets a test act as the administrator of any tenant by sending the header {@code X-Test-Tenant: <tenant id>}: the
 * request's session then holds a Zer0 admin session for that tenant. Without the header nothing changes.
 */
@TestConfiguration
public class TwoTenantAdminConfig {

    public static final String HEADER = "X-Test-Tenant";

    @Bean
    MockMvcBuilderCustomizer headerAdminSignIn(Clock clock) {
        return builder -> builder.apply(new MockMvcConfigurer() {
            @Override
            public RequestPostProcessor beforeMockMvcCreated(ConfigurableMockMvcBuilder<?> b,
                    WebApplicationContext context) {
                return request -> {
                    String tenant = request.getHeader(HEADER);
                    if (tenant != null) {
                        TestAdmin.signIn(request.getSession(true), Long.parseLong(tenant), clock.instant());
                    }
                    return request;
                };
            }
        });
    }
}
