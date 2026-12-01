package com.tools0.web.slack;

import com.tools0.slack.FakeSlackOAuth;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** Slack's OAuth endpoint and the clock, replaced with fakes in a full application context. */
@TestConfiguration
public class MultiTenantTestConfig {

    @Bean
    @Primary
    FakeSlackOAuth fakeSlackOAuth() {
        return new FakeSlackOAuth();
    }

    @Bean
    @Primary
    MutableClock mutableClock() {
        return new MutableClock();
    }
}
