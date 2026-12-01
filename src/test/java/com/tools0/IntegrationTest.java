package com.tools0;

import com.tools0.tenant.Tenant;
import com.tools0.tenant.TenantService;
import com.tools0.tenant.local.LocalTenantResolver;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.context.annotation.Import;
import com.tools0.web.admin.AutoAdminSignIn;

/**
 * Base for tests that need the real application context and the real Postgres test
 * database. Every test starts from empty tables and one tenant (the configured local one). No real credentials
 * are ever loaded (see application-test.yml). MockMvc requests to the admin pages are signed in as the configured
 * tenant's admin unless the test says otherwise ({@link AutoAdminSignIn}).
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(AutoAdminSignIn.class)
public abstract class IntegrationTest {

    @Autowired
    protected JdbcClient jdbc;

    @Autowired
    protected TenantService tenants;

    @Autowired
    protected LocalTenantResolver local;

    protected Tenant tenant;

    @BeforeEach
    void resetDatabase() {
        jdbc.sql("TRUNCATE interaction, conversation, sync_run, document, source, tenant RESTART IDENTITY CASCADE")
                .update();
        local.reset();
        tenant = local.tenant();
    }
}
