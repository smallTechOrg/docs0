package com.tools0.web.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpServer;
import com.tools0.agent.LlmClient;
import com.tools0.agent.ModelProviderStore;
import com.tools0.agent.RoutingLlmClient;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * TOOLS0_LLM_BASE_URL, TOOLS0_LLM_MODEL and TOOLS0_LLM_API_KEY all set: that endpoint is the model, it outranks the
 * Model page's stored choice, the page shows it read-only, and its prices feed the budget. A local fake stands in for
 * the gateway.
 */
@org.springframework.test.context.TestPropertySource(properties = "tools0.encryption-key=dG9vbHMwLXRlc3Qta2V5LTMyLWJ5dGVzLWxvbmchISE=")
class ModelPageDeploymentConfigTest extends com.tools0.Phase6IntegrationTest {

    static final String KEY = "r0-sk-deployment-secret-9876";
    static final AtomicReference<String> AUTH = new AtomicReference<>();
    static final HttpServer SERVER = startServer();

    static HttpServer startServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1/chat/completions", exchange -> {
                AUTH.set(exchange.getRequestHeaders().getFirst("Authorization"));
                byte[] body = """
                        {"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":null,
                         "tool_calls":[{"id":"c1","type":"function","function":{"name":"reply","arguments":"{\\"text\\":\\"OK\\"}"}}]}}],
                         "usage":{"prompt_tokens":1200,"completion_tokens":30,"total_tokens":1230}}"""
                        .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @DynamicPropertySource
    static void deploymentModel(DynamicPropertyRegistry registry) {
        registry.add("tools0.llm.base-url", () -> "http://127.0.0.1:" + SERVER.getAddress().getPort() + "/v1");
        registry.add("tools0.llm.model", () -> "claude-sonnet-5-5");
        registry.add("tools0.llm.api-key", () -> KEY);
        registry.add("tools0.llm.input-price-per-mtok", () -> "3");
        registry.add("tools0.llm.output-price-per-mtok", () -> "15");
    }

    @AfterAll
    static void stopServer() {
        SERVER.stop(0);
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    ModelProviderStore store;

    @Autowired
    RoutingLlmClient router;

    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    @AfterEach
    void clean() {
        jdbc.sql("DELETE FROM model_provider").update();
        store.invalidate();
    }

    @Test
    void theDeploymentsEndpointIsUsedWithItsKeyAndPrices() {
        assertThat(store.managedByDeployment()).isTrue();
        assertThat(router.ready()).isTrue();
        assertThat(router.activeModel()).isEqualTo("claude-sonnet-5-5 (OpenAI-compatible, set by the deployment)");
        assertThat(router.costOf(1_000_000, 1_000_000)).isEqualByComparingTo(new BigDecimal("18"));

        LlmClient.LlmTurn turn = router.oneShot("s", "u", new LlmClient.ToolSpec("reply", "d",
                Map.of("text", Map.of("type", "string")), List.of("text"), true));

        assertThat(turn.toolCalls()).hasSize(1);
        assertThat(turn.inputTokens()).isEqualTo(1200);
        assertThat(turn.outputTokens()).isEqualTo(30);
        assertThat(AUTH.get()).isEqualTo("Bearer " + KEY);
        assertThat(store.openAi().orElseThrow().toString()).doesNotContain(KEY);
    }

    @Autowired
    com.tools0.tenant.TenantService tenants;

    @Autowired
    com.tools0.budget.UsageLog usageLog;

    @Test
    void theModelCheckJobCallsTheDeploymentsModelAndRecordsTheCost() {
        long tenant = tenants.active().getFirst().id();
        jdbc.sql("DELETE FROM usage_log WHERE purpose = 'model_check'").update();

        new com.tools0.job.ModelCheck(router, tenants, usageLog).run(
                new com.tools0.job.JobRunner.Job("model-check", java.util.OptionalLong.of(tenant),
                        java.util.OptionalLong.empty()));

        var row = jdbc.sql("SELECT input_tokens, output_tokens, cost_usd FROM usage_log WHERE purpose = 'model_check'")
                .query((rs, n) -> new Object[] {rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3)}).single();
        assertThat(row[0]).isEqualTo(1200L);
        assertThat(row[1]).isEqualTo(30L);
        // 1200 x $3 + 30 x $15 per million tokens
        assertThat((BigDecimal) row[2]).isEqualByComparingTo(new BigDecimal("0.00405"));
        assertThat(AUTH.get()).isEqualTo("Bearer " + KEY);
        jdbc.sql("DELETE FROM usage_log WHERE purpose = 'model_check'").update();
    }

    @Test
    void itOutranksWhatWasSavedOnTheModelPage() {
        jdbc.sql("""
                INSERT INTO model_provider (id, provider, base_url, model, input_price_per_mtok, output_price_per_mtok)
                VALUES (1, 'openai', 'https://other.example/v1', 'gpt-other', 1, 1)""").update();
        store.invalidate();

        assertThat(store.openAi().orElseThrow().model()).isEqualTo("claude-sonnet-5-5");
        assertThat(router.costOf(1_000_000, 0)).isEqualByComparingTo(new BigDecimal("3"));
    }

    @Test
    void thePageSaysSoAndOffersNoForm() throws Exception {
        String html = mvc.perform(get("/admin/model")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();

        assertThat(html).contains("Set by the deployment").contains("TOOLS0_LLM_BASE_URL")
                .contains("claude-sonnet-5-5").contains("/v1")
                .doesNotContain("name=\"provider\"").doesNotContain(KEY);
    }

    @Test
    void savingIsRefusedAndChangesNothing() throws Exception {
        MockHttpSession session = new MockHttpSession();
        mvc.perform(get("/admin/model").session(session));
        String csrf = AdminGuard.csrfToken(session);

        var flash = mvc.perform(post("/admin/model").session(session).param("_csrf", csrf)
                        .param("provider", "openai").param("baseUrl", "https://other.example/v1")
                        .param("model", "gpt-other").param("inputPrice", "1").param("outputPrice", "1"))
                .andExpect(status().is3xxRedirection())
                .andReturn().getFlashMap();

        assertThat(String.valueOf(flash.get("error"))).contains("set by the deployment");
        assertThat(jdbc.sql("SELECT count(*) FROM model_provider").query(Long.class).single()).isZero();
        assertThat(store.openAi().orElseThrow().model()).isEqualTo("claude-sonnet-5-5");
    }
}
