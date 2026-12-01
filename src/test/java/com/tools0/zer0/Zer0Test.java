package com.tools0.zer0;

import com.tools0.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Base for the Zer0 identity tests: the hosted single-company setup (operator password set) pointed at the local
 * {@link FakeZer0}, with Zer0 sign-in configured and TOOLS0_LEGACY_LOGIN left blank (so off). The Zer0 tenant
 * {@code smalltech-in} maps to the tools0 tenant {@code smalltech}. All subclasses share one application context.
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "tools0.admin-password=operator-pw",
        "tools0.public-url=http://localhost:8080",
        "tools0.zer0.client-id=" + FakeZer0.CLIENT_ID,
        "tools0.zer0.client-secret=" + FakeZer0.CLIENT_SECRET,
        "tools0.zer0.tenant-map=smalltech-in:smalltech"
})
public abstract class Zer0Test extends IntegrationTest {

    protected static final FakeZer0 ZER0 = FakeZer0.shared();

    @DynamicPropertySource
    static void issuer(DynamicPropertyRegistry registry) {
        registry.add("tools0.zer0.issuer", () -> ZER0.issuer);
    }

    @Autowired
    protected MockMvc mvc;

    @Autowired
    protected com.tools0.web.IpRateLimiter limiter;

    @BeforeEach
    void resetZer0() {
        ZER0.reset();
        limiter.reset();
    }
}
