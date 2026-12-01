package com.tools0.agent;

import static com.tools0.source.figma.FakeFigma.Node.frame;
import static com.tools0.source.figma.FakeFigma.Node.page;
import static com.tools0.source.figma.FakeFigma.Node.text;
import static org.assertj.core.api.Assertions.assertThat;

import com.tools0.IntegrationTest;
import com.tools0.agent.Agent.AgentRequest;
import com.tools0.agent.Agent.AgentResult;
import com.tools0.agent.LlmClient.ToolCall;
import com.tools0.config.Tools0Properties;
import com.tools0.crypto.TokenCipher;
import com.tools0.knowledge.Audience;
import com.tools0.knowledge.DocumentStore;
import com.tools0.knowledge.KnowledgeSearch;
import com.tools0.source.SourceCredentialRepository;
import com.tools0.source.SourceRepository;
import com.tools0.source.SyncRun;
import com.tools0.source.SyncRunRepository;
import com.tools0.source.SyncService;
import com.tools0.source.drive.DriveTestSetup;
import com.tools0.source.figma.FakeFigma;
import com.tools0.source.figma.FigmaConnection;
import com.tools0.source.figma.FigmaConnector;
import com.tools0.source.figma.FigmaSelection;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * End to end from a fake Figma server: a synced Figma file is found by search_knowledge (also with the FIGMA
 * filter), read, quoted, verified and cited with its Figma link.
 */
class FigmaCitationTest extends IntegrationTest {

    private static final String QUOTE = "Refunds are issued within 5 business days";

    @Autowired KnowledgeSearch search;
    @Autowired DocumentStore store;
    @Autowired SourceRepository sources;
    @Autowired SourceCredentialRepository credentials;
    @Autowired SyncRunRepository runs;
    @Autowired SyncService syncService;

    final ScriptedLlm llm = new ScriptedLlm();
    FakeFigma figma;

    @BeforeEach
    void syncAFigmaFile() throws Exception {
        figma = new FakeFigma();
        figma.team("111", "Design team", "p1");
        figma.project("p1", "Checkout", "KEY9");
        figma.file("KEY9", "Refund flow", "2026-11-02T09:30:00Z", page("0:1", "Screens",
                frame("7:1", "Refund confirmation", text("7:2", QUOTE + "."))));
        FigmaConnection connection = new FigmaConnection(new TokenCipher(DriveTestSetup.ENCRYPTION_KEY), sources,
                credentials, store);
        connection.connect(tenant.id(), "Asha", FakeFigma.GOOD_TOKEN);
        connection.save(tenant.id(), new FigmaSelection(List.of(new FigmaSelection.Team("111", "Design team", true)),
                List.of()));
        FigmaConnector connector = new FigmaConnector(figma.client(), connection, store, runs, 100_000);
        assertThat(syncService.run(tenant.id(), connector).orElseThrow().status()).isEqualTo(SyncRun.OK);
    }

    @AfterEach
    void stop() {
        figma.close();
    }

    @Test
    void aFigmaFileIsFoundReadAndCitedWithItsLink() {
        long id = search.search(tenant.id(), Audience.sharedOnly(), "refunds", 5).hits().get(0).documentId();
        ToolCall find = llm.call("search_knowledge", "query", "refunds business days", "source_kinds", List.of("FIGMA"));
        ToolCall read = llm.call("read_document", "document_id", id);
        ToolCall submit = llm.call("submit_answer", "kind", "answer", "answer", "Within 5 business days [1].",
                "confidence", "high", "citations", List.of(Map.of("document_id", id, "quote", QUOTE)),
                "follow_ups", List.of(), "suggested_people", List.of());
        llm.calls(find).calls(read).calls(submit);

        AgentResult result = service().answer(new AgentRequest(tenant.id(), Audience.of("U1", "U2"),
                "how fast are refunds?", List.of()), p -> {});

        assertThat(llm.resultFor(find).isError()).isFalse();
        assertThat(llm.resultFor(find).content()).contains("Refund flow", "source: FIGMA");
        assertThat(llm.resultFor(read).content()).contains("Frame: Refund confirmation",
                "Link: https://www.figma.com/design/KEY9/Refund-flow?node-id=7-1", QUOTE);
        assertThat(result.citations()).hasSize(1);
        assertThat(result.citations().get(0).url()).isEqualTo("https://www.figma.com/design/KEY9/Refund-flow");
        assertThat(result.citations().get(0).title()).isEqualTo("Refund flow");
        assertThat(result.citations().get(0).quote()).isEqualTo(QUOTE);
        assertThat(SystemPrompt.TEXT).contains("Figma files (source FIGMA) are designs");
    }

    private AgentService service() {
        Tools0Properties properties = new Tools0Properties(null, new Tools0Properties.Anthropic("test-key",
                "claude-sonnet-5-5", new BigDecimal("2.00"), new BigDecimal("10.00"), 12),
                null, null, null, null, null, null, null);
        return new AgentService(llm, search, properties, Clock.fixed(Instant.parse("2026-11-17T09:30:00Z"), ZoneOffset.UTC));
    }
}
