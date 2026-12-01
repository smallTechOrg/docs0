package com.tools0.source.figma;

import static com.tools0.source.figma.FakeFigma.Node.frame;
import static com.tools0.source.figma.FakeFigma.Node.group;
import static com.tools0.source.figma.FakeFigma.Node.page;
import static com.tools0.source.figma.FakeFigma.Node.text;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tools0.source.SourceAccessException;
import com.tools0.source.figma.FakeFigma.Resp;
import com.tools0.source.figma.FigmaClient.Comment;
import com.tools0.source.figma.FigmaClient.FileSummary;
import com.tools0.source.figma.FigmaClient.FileTree;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The real Figma client against a local stand-in for the REST API: what is sent (paths, query, the token
 * header) and how replies, refusals and rate limits are handled. It cannot prove that Figma's real API matches
 * the documented shapes used here.
 */
class HttpFigmaClientTest {

    private static final String TOKEN = FakeFigma.GOOD_TOKEN;

    FakeFigma figma;
    HttpFigmaClient client;

    @BeforeEach
    void start() throws IOException {
        figma = new FakeFigma();
        client = figma.client();
        figma.team("111", "Design team", "p1");
        figma.project("p1", "Mobile app", "KEY1");
        FakeFigma.File f = figma.file("KEY1", "Checkout redesign", "2026-11-02T09:30:00Z",
                page("0:1", "Flows",
                        frame("1:2", "Payment step", text("1:3", "Pay now"), group("1:4", "Card", text("1:5", "Card number"))),
                        text("1:9", "Release notes on the canvas")),
                page("0:2", "Archive", frame("2:1", "Old step")));
        f.version = "4242";
        f.editorType = "figma";
        f.editor = "Priya Nair";
        f.comments.add(new FakeFigma.Comment("c1", null, "Priya Nair", "Should this be green?", "2026-11-02T10:00:00Z",
                "2026-11-03T08:00:00Z", "1:2"));
        f.comments.add(new FakeFigma.Comment("c2", "c1", "Asha Rao", "Yes, brand green.", "2026-11-02T11:00:00Z",
                null, null));
    }

    @AfterEach
    void stop() {
        figma.close();
    }

    @Test
    void sendsTheTokenHeaderAndReadsWhoItBelongsTo() throws IOException {
        FigmaClient.Me me = client.me(TOKEN);

        assertThat(me).isEqualTo(new FigmaClient.Me("Asha Rao", "asha@example.com"));
        assertThat(figma.requests).containsExactly("/v1/me");
        assertThat(figma.tokensSeen).containsExactly(TOKEN);
    }

    @Test
    void listsATeamsProjectsAndAProjectsFiles() throws IOException {
        FigmaClient.TeamProjects team = client.projects(TOKEN, "111");
        List<FileSummary> files = client.files(TOKEN, "p1");

        assertThat(team.teamName()).isEqualTo("Design team");
        assertThat(team.projects()).containsExactly(new FigmaClient.Project("p1", "Mobile app"));
        assertThat(files).containsExactly(new FileSummary("KEY1", "Checkout redesign",
                Instant.parse("2026-11-02T09:30:00Z")));
        assertThat(figma.requests).containsExactly("/v1/teams/111/projects", "/v1/projects/p1/files");
    }

    @Test
    void readsAFileTwoLevelsDeepOnly() throws IOException {
        FileTree tree = client.file(TOKEN, "KEY1");

        assertThat(figma.requests).containsExactly("/v1/files/KEY1?depth=2");
        assertThat(tree.name()).isEqualTo("Checkout redesign");
        assertThat(tree.version()).isEqualTo("4242");
        assertThat(tree.editorType()).isEqualTo("figma");
        assertThat(tree.lastModified()).isEqualTo(Instant.parse("2026-11-02T09:30:00Z"));
        assertThat(tree.pages()).extracting(FigmaClient.Page::name).containsExactly("Flows", "Archive");
        assertThat(tree.pages().get(0).frames()).containsExactly(
                new FigmaClient.Frame("1:2", "Payment step", "FRAME", List.of()),
                new FigmaClient.Frame("1:9", "Release notes on the", "TEXT", List.of("Release notes on the canvas")));
    }

    @Test
    void readsTheTextUnderChosenNodesInBatchesWithTheIdsParameter() throws IOException {
        List<String> ids = new ArrayList<>(List.of("1:2", "2:1"));
        for (int i = 0; i < HttpFigmaClient.IDS_PER_CALL; i++) {
            ids.add("9:" + i);
        }

        Map<String, List<String>> texts = client.texts(TOKEN, "KEY1", ids);

        assertThat(texts).containsEntry("1:2", List.of("Pay now", "Card number")).containsEntry("2:1", List.of());
        assertThat(figma.requests).hasSize(2);
        assertThat(figma.requests.get(0)).startsWith("/v1/files/KEY1?ids=1:2,2:1,9:0,");
    }

    @Test
    void readsCommentsWithAuthorsRepliesResolutionAndPins() throws IOException {
        List<Comment> comments = client.comments(TOKEN, "KEY1");

        assertThat(figma.requests).containsExactly("/v1/files/KEY1/comments");
        assertThat(comments).containsExactly(
                new Comment("c1", null, "Priya Nair", "Should this be green?", Instant.parse("2026-11-02T10:00:00Z"),
                        Instant.parse("2026-11-03T08:00:00Z"), "1:2"),
                new Comment("c2", "c1", "Asha Rao", "Yes, brand green.", Instant.parse("2026-11-02T11:00:00Z"), null,
                        null));
    }

    @Test
    void theLastEditorComesFromTheNewestVersionAndIsNullWhenFigmaWillNotSay() throws IOException {
        assertThat(client.lastEditor(TOKEN, "KEY1")).isEqualTo("Priya Nair");

        figma.next.add(Resp.of(403, "{\"status\":403,\"err\":\"Invalid scope(s): file_versions:read\"}"));
        assertThat(client.lastEditor(TOKEN, "KEY1")).isNull();
        assertThat(client.lastEditor(TOKEN, "NOPE")).isNull();
    }

    @Test
    void a401IsARejectedToken() {
        figma.rejectStatus = 401;

        assertThatThrownBy(() -> client.me("figd_wrong")).isInstanceOf(SourceAccessException.class)
                .hasMessage(HttpFigmaClient.REJECTED);
        assertThat(figma.sleeps).isEmpty();
    }

    @Test
    void a403InvalidTokenIsARejectedTokenAndOther403sAreNot() {
        assertThatThrownBy(() -> client.projects("figd_wrong", "111")).isInstanceOf(SourceAccessException.class)
                .hasMessage("Figma rejected the access token (it may have expired). Reconnect Figma on the Sources page.");

        figma.next.add(Resp.of(403, "{\"status\":403,\"err\":\"Token expired\"}"));
        assertThatThrownBy(() -> client.file(TOKEN, "KEY1")).isInstanceOf(SourceAccessException.class);

        figma.next.add(Resp.of(403, "{\"status\":403,\"err\":\"Invalid scope(s): projects:read\"}"));
        assertThatThrownBy(() -> client.projects(TOKEN, "111")).isInstanceOf(SourceAccessException.class)
                .hasMessage(HttpFigmaClient.MISSING_SCOPE);

        figma.next.add(Resp.of(403, "{\"status\":403,\"err\":\"Forbidden\"}"));
        assertThatThrownBy(() -> client.file(TOKEN, "KEY1")).isInstanceOf(IOException.class)
                .isNotInstanceOf(SourceAccessException.class).hasMessage("Figma refused access (HTTP 403)");
    }

    @Test
    void rateLimitsAreWaitedOutAsRetryAfterSaysThenTheCallSucceeds() throws IOException {
        figma.next.add(new Resp(429, "{\"status\":429,\"err\":\"Rate limit exceeded\"}", Map.of("Retry-After", "3")));
        figma.next.add(new Resp(429, "{}", Map.of("Retry-After", "20")));

        assertThat(client.files(TOKEN, "p1")).hasSize(1);

        assertThat(figma.sleeps).containsExactly(3L, 20L);
        assertThat(figma.requests).hasSize(3);
    }

    @Test
    void aRetryAfterLongerThanToolsWaitsFailsAtOnceWithTheWait() {
        figma.next.add(new Resp(429, "{}", Map.of("Retry-After", "7200")));

        assertThatThrownBy(() -> client.files(TOKEN, "p1")).isInstanceOf(FigmaClient.RateLimited.class)
                .hasMessageContaining("asks it to wait 2 hours");
        assertThat(figma.sleeps).isEmpty();
    }

    @Test
    void keepsRateLimitedAfterTheBoundedRetriesAndSaysSo() {
        for (int i = 0; i <= HttpFigmaClient.MAX_RETRIES; i++) {
            figma.next.add(Resp.of(429, "{}"));
        }

        assertThatThrownBy(() -> client.files(TOKEN, "p1")).isInstanceOf(FigmaClient.RateLimited.class)
                .hasMessageContaining("Figma is limiting how fast");
        assertThat(figma.sleeps).hasSize(HttpFigmaClient.MAX_RETRIES)
                .allMatch(s -> s <= HttpFigmaClient.MAX_WAIT_SECONDS);
    }

    @Test
    void otherFailuresNeverMentionTheTokenOrTheBody() {
        figma.next.add(Resp.of(500, "boom " + TOKEN));
        figma.next.add(Resp.of(500, "boom"));
        figma.next.add(Resp.of(500, "boom"));
        figma.next.add(Resp.of(500, "boom"));
        figma.next.add(Resp.of(500, "boom"));
        figma.next.add(Resp.of(200, "not json " + TOKEN));

        assertThatThrownBy(() -> client.me(TOKEN)).isInstanceOf(IOException.class).hasMessage("Figma answered HTTP 500");
        assertThatThrownBy(() -> client.me(TOKEN)).isInstanceOf(IOException.class)
                .hasMessage("Figma sent a reply tools0 could not read");
        assertThatThrownBy(() -> client.files(TOKEN, "missing")).isInstanceOf(IOException.class)
                .hasMessage("Figma could not find it (HTTP 404)");
    }

    @Test
    void anUnreachableFigmaGivesAMessageWithNoUrlOrToken() {
        figma.close();

        assertThatThrownBy(() -> client.me(TOKEN)).isInstanceOf(IOException.class)
                .hasMessageStartingWith("Could not reach Figma").hasMessageNotContaining(TOKEN)
                .hasMessageNotContaining("127.0.0.1");
    }
}
