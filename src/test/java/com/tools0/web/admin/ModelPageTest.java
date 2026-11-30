package com.tools0.web.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tools0.agent.ModelProviderStore;
import com.tools0.agent.RoutingLlmClient;
import com.sun.net.httpserver.HttpServer;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;

@org.springframework.test.context.TestPropertySource(properties = "tools0.encryption-key=dG9vbHMwLXRlc3Qta2V5LTMyLWJ5dGVzLWxvbmchISE=")
class ModelPageTest extends com.tools0.Phase6IntegrationTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    ModelProviderStore store;

    @Autowired
    RoutingLlmClient router;

    @Autowired
    JdbcClient jdbc;

    HttpServer server;
    String base;

    @BeforeEach
    void setUp() throws Exception {
        jdbc.sql("DELETE FROM model_provider").update();
        store.invalidate();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            byte[] body = """
                    {"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":null,
                     "tool_calls":[{"id":"c1","type":"function","function":{"name":"reply","arguments":"{\\"text\\":\\"OK\\"}"}}]}}]}"""
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
        jdbc.sql("DELETE FROM model_provider").update();
        store.invalidate();
    }

    private String csrf(MockHttpSession session) throws Exception {
        String html = mvc.perform(get("/admin/model").session(session)).andReturn().getResponse().getContentAsString();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"").matcher(html);
        assertThat(m.find()).isTrue();
        return m.group(1);
    }

    @Test
    void showsAnthropicFromTheEnvironmentByDefault() throws Exception {
        String html = mvc.perform(get("/admin/model")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();

        assertThat(html).contains("OpenAI-compatible endpoint").contains("href=\"/admin/model\" class=\"on\"");
        assertThat(store.openAi()).isEmpty();
    }

    @Test
    void savingAnOpenAiEndpointSwitchesTheModelAndItsPricesAndSwitchingBackRestoresAnthropic() throws Exception {
        MockHttpSession session = new MockHttpSession();
        mvc.perform(post("/admin/model").session(session).param("_csrf", csrf(session))
                        .param("provider", "openai").param("baseUrl", base).param("model", "gpt-test")
                        .param("apiKey", "sk-abcdefgh1234").param("inputPrice", "1").param("outputPrice", "2"))
                .andExpect(status().is3xxRedirection())
                .andDo(r -> assertThat(r.getFlashMap().get("error")).isNull());

        assertThat(store.openAi()).isPresent();
        assertThat(store.openAi().get().apiKey()).isEqualTo("sk-abcdefgh1234");
        assertThat(router.activeModel()).isEqualTo("gpt-test (OpenAI-compatible)");
        assertThat(router.costOf(1_000_000, 1_000_000)).isEqualByComparingTo(new BigDecimal("3"));
        assertThat(router.oneShot("s", "u", new com.tools0.agent.LlmClient.ToolSpec("reply", "d",
                java.util.Map.of("text", java.util.Map.of("type", "string")), java.util.List.of("text"), true))
                .toolCalls()).hasSize(1);
        String stored = jdbc.sql("SELECT api_key_encrypted FROM model_provider").query(String.class).single();
        assertThat(stored).doesNotContain("sk-abcdefgh1234");
        String html = mvc.perform(get("/admin/model").session(session)).andReturn().getResponse().getContentAsString();
        assertThat(html).contains("ends in 1234").doesNotContain("sk-abcdefgh1234");

        // Saving again with the key left blank keeps it.
        mvc.perform(post("/admin/model").session(session).param("_csrf", csrf(session))
                .param("provider", "openai").param("baseUrl", base).param("model", "gpt-test-2")
                .param("inputPrice", "1").param("outputPrice", "2"));
        assertThat(store.openAi().get().apiKey()).isEqualTo("sk-abcdefgh1234");
        assertThat(store.openAi().get().model()).isEqualTo("gpt-test-2");

        mvc.perform(post("/admin/model").session(session).param("_csrf", csrf(session)).param("provider", "anthropic"));
        assertThat(store.openAi()).isEmpty();
    }

    @Test
    void theTestButtonCallsTheEndpointWithoutSaving() throws Exception {
        MockHttpSession session = new MockHttpSession();
        var flash = mvc.perform(post("/admin/model").session(session).param("_csrf", csrf(session))
                        .param("provider", "openai").param("baseUrl", base).param("model", "gpt-test")
                        .param("action", "test"))
                .andReturn().getFlashMap();

        assertThat(String.valueOf(flash.get("notice"))).startsWith("Test passed");
        assertThat(store.openAi()).isEmpty();
    }

    @Test
    void anInvalidUrlOrPriceChangesNothing() throws Exception {
        MockHttpSession session = new MockHttpSession();
        var flash = mvc.perform(post("/admin/model").session(session).param("_csrf", csrf(session))
                        .param("provider", "openai").param("baseUrl", "ftp://x").param("model", "m"))
                .andReturn().getFlashMap();
        assertThat(String.valueOf(flash.get("error"))).contains("https://");

        flash = mvc.perform(post("/admin/model").session(session).param("_csrf", csrf(session))
                        .param("provider", "openai").param("baseUrl", base).param("model", "m")
                        .param("inputPrice", "-1"))
                .andReturn().getFlashMap();
        assertThat(String.valueOf(flash.get("error"))).contains("negative");
        assertThat(store.openAi()).isEmpty();
    }
}
