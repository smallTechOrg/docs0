package com.tools0.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tools0.agent.LlmClient.LlmTurn;
import com.tools0.agent.LlmClient.StopReason;
import com.tools0.agent.LlmClient.ToolResult;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OpenAiCompatibleLlmClientTest {

    HttpServer server;
    final Queue<String[]> replies = new ConcurrentLinkedQueue<>(); // {status, body}
    final List<JsonObject> requests = new CopyOnWriteArrayList<>();
    final List<String> auth = new CopyOnWriteArrayList<>();
    String base;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            requests.add(JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(),
                    StandardCharsets.UTF_8)).getAsJsonObject());
            auth.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
            String[] reply = replies.poll();
            byte[] body = reply[1].getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(Integer.parseInt(reply[0]), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/";
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void aModelThatRefusesAForcedToolGetsAutoAndIsRememberedAsSuch() {
        String refusal = """
                {"error":{"code":"upstream_rejected_request","type":"invalid_request_error","message":"meshapi: The model \
                returned the following errors: tool_choice: type \\"tool\\" and \\"any\\" are not supported for this model."}}""";
        String answer = """
                {"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":null,
                 "tool_calls":[{"id":"c1","type":"function","function":{"name":"reply","arguments":"{\\"text\\":\\"OK\\"}"}}]}}],
                 "usage":{"prompt_tokens":392,"completion_tokens":47}}""";
        replies.add(new String[] {"400", refusal});
        replies.add(new String[] {"200", answer});
        replies.add(new String[] {"200", answer});
        var client = new OpenAiCompatibleLlmClient(base, "claude-sonnet-5-5", "sk-test-1234");
        LlmClient.ToolSpec reply = new LlmClient.ToolSpec("reply", "Reply.",
                java.util.Map.of("text", java.util.Map.of("type", "string")), List.of("text"), true);

        LlmTurn first = client.oneShot("Call the reply tool.", "Say OK.", reply);
        LlmTurn second = client.oneShot("Call the reply tool.", "Say OK.", reply);

        assertThat(first.toolCalls()).hasSize(1);
        assertThat(second.toolCalls()).hasSize(1);
        assertThat(requests).hasSize(3);
        assertThat(requests.get(0).get("tool_choice").isJsonObject()).isTrue();
        assertThat(requests.get(1).get("tool_choice").getAsString()).isEqualTo("auto");
        assertThat(requests.get(2).get("tool_choice").getAsString()).isEqualTo("auto");
    }

    @Test
    void anotherBadRequestIsNotRetried() {
        replies.add(new String[] {"400", "{\"error\":{\"type\":\"invalid_request_error\",\"message\":\"max_tokens too large\"}}"});
        var client = new OpenAiCompatibleLlmClient(base, "m", "k");
        LlmClient.ToolSpec reply = new LlmClient.ToolSpec("reply", "Reply.",
                java.util.Map.of("text", java.util.Map.of("type", "string")), List.of("text"), true);

        assertThatThrownBy(() -> client.oneShot("s", "u", reply)).isInstanceOf(LlmClient.LlmException.class);
        assertThat(requests).hasSize(1);
    }

    @Test
    void runsAToolLoopKeepingTheHistoryInOpenAiShape() {
        replies.add(new String[] {"200", """
                {"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":null,
                 "tool_calls":[{"id":"call_1","type":"function","function":{"name":"search_knowledge",
                 "arguments":"{\\"query\\":\\"refund policy\\",\\"limit\\":5}"}}]}}],
                 "usage":{"prompt_tokens":120,"completion_tokens":30}}"""});
        replies.add(new String[] {"200", """
                {"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"Refunds take 5 days."}}],
                 "usage":{"prompt_tokens":200,"completion_tokens":10}}"""});
        var client = new OpenAiCompatibleLlmClient(base, "test-model", "sk-test-1234");
        var session = client.start("You answer from documents.", KnowledgeTools.SPECS);

        LlmTurn first = session.send("What is the refund policy?");

        assertThat(first.stopReason()).isEqualTo(StopReason.TOOL_USE);
        assertThat(first.toolCalls()).hasSize(1);
        assertThat(first.toolCalls().get(0).name()).isEqualTo("search_knowledge");
        assertThat(first.toolCalls().get(0).input()).containsEntry("query", "refund policy").containsEntry("limit", 5L);
        assertThat(first.inputTokens()).isEqualTo(120);
        assertThat(first.outputTokens()).isEqualTo(30);

        LlmTurn second = session.sendToolResults(List.of(new ToolResult("call_1", "doc 7: 5 days", false)), "Answer now.");

        assertThat(second.stopReason()).isEqualTo(StopReason.END_TURN);
        assertThat(second.text()).isEqualTo("Refunds take 5 days.");
        JsonObject sent = requests.get(1);
        assertThat(sent.get("model").getAsString()).isEqualTo("test-model");
        var messages = sent.getAsJsonArray("messages");
        assertThat(messages.get(0).getAsJsonObject().get("role").getAsString()).isEqualTo("system");
        assertThat(messages.get(1).getAsJsonObject().get("role").getAsString()).isEqualTo("user");
        assertThat(messages.get(2).getAsJsonObject().get("role").getAsString()).isEqualTo("assistant");
        assertThat(messages.get(2).getAsJsonObject().getAsJsonArray("tool_calls")).hasSize(1);
        assertThat(messages.get(3).getAsJsonObject().get("role").getAsString()).isEqualTo("tool");
        assertThat(messages.get(3).getAsJsonObject().get("tool_call_id").getAsString()).isEqualTo("call_1");
        assertThat(messages.get(4).getAsJsonObject().get("content").getAsString()).isEqualTo("Answer now.");
        var tool = sent.getAsJsonArray("tools").get(0).getAsJsonObject();
        assertThat(tool.get("type").getAsString()).isEqualTo("function");
        assertThat(tool.getAsJsonObject("function").getAsJsonObject("parameters").get("type").getAsString())
                .isEqualTo("object");
        assertThat(auth).containsOnly("Bearer sk-test-1234");
    }

    @Test
    void oneShotForcesTheToolAndSendsNoKeyWhenThereIsNone() {
        replies.add(new String[] {"200", """
                {"choices":[{"finish_reason":"stop","message":{"content":"","tool_calls":[{"id":"c","type":"function",
                 "function":{"name":"verdict","arguments":{"correction":true}}}]}}]}"""});
        var spec = new LlmClient.ToolSpec("verdict", "d", java.util.Map.of("correction", java.util.Map.of("type", "boolean")),
                List.of("correction"), true);

        LlmTurn turn = new OpenAiCompatibleLlmClient(base, "m", "").oneShot("sys", "user", spec);

        assertThat(turn.stopReason()).isEqualTo(StopReason.TOOL_USE);
        assertThat(turn.toolCalls().get(0).input()).containsEntry("correction", true);
        assertThat(requests.get(0).getAsJsonObject("tool_choice").getAsJsonObject("function").get("name").getAsString())
                .isEqualTo("verdict");
        assertThat(auth).containsOnly("null");
    }

    @Test
    void anErrorResponseBecomesAnLlmExceptionWithTheProvidersCodeAndNoKey() {
        replies.add(new String[] {"401", """
                {"error":{"message":"Incorrect API key provided","type":"invalid_request_error","code":"invalid_api_key"}}"""});

        assertThatThrownBy(() -> new OpenAiCompatibleLlmClient(base, "m", "sk-secret-value").start("s", List.of()).send("hi"))
                .isInstanceOf(LlmClient.LlmException.class)
                .hasMessageContaining("Incorrect API key")
                .satisfies(e -> {
                    assertThat(((LlmClient.LlmException) e).type()).contains("HTTP 401");
                    assertThat(e.getMessage()).doesNotContain("sk-secret-value");
                });
    }

    @Test
    void lengthAndContentFilterMapToMaxTokensAndRefusal() {
        replies.add(new String[] {"200", "{\"choices\":[{\"finish_reason\":\"length\",\"message\":{\"content\":\"abc\"}}]}"});
        replies.add(new String[] {"200", "{\"choices\":[{\"finish_reason\":\"content_filter\",\"message\":{\"content\":null}}]}"});
        var client = new OpenAiCompatibleLlmClient(base + "chat/completions", "m", null);

        assertThat(client.start("s", List.of()).send("a").stopReason()).isEqualTo(StopReason.MAX_TOKENS);
        assertThat(client.start("s", List.of()).send("b").stopReason()).isEqualTo(StopReason.REFUSAL);
    }
}
