package com.tools0;

import com.tools0.web.admin.FakeSlackConfig;
import com.tools0.web.admin.FakeThemesLlmConfig;
import com.tools0.web.admin.TwoTenantAdminConfig;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

/**
 * The Phase 6 integration tests share one application context (fake Slack, a fake model that answers the themes
 * call, a header sign-in for admin pages of any tenant, and a configured API key), so the suite does not open a database pool per test class.
 */
@AutoConfigureMockMvc
@Import({FakeSlackConfig.class, FakeThemesLlmConfig.class, TwoTenantAdminConfig.class})
@TestPropertySource(properties = "tools0.anthropic.api-key=test-key")
public abstract class Phase6IntegrationTest extends IntegrationTest {
}
