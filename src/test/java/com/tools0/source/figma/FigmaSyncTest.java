package com.tools0.source.figma;

import static com.tools0.source.figma.FakeFigma.Node.frame;
import static com.tools0.source.figma.FakeFigma.Node.page;
import static com.tools0.source.figma.FakeFigma.Node.text;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tools0.IntegrationTest;
import com.tools0.crypto.TokenCipher;
import com.tools0.knowledge.Audience;
import com.tools0.knowledge.Document;
import com.tools0.knowledge.DocumentStore;
import com.tools0.knowledge.KnowledgeSearch;
import com.tools0.knowledge.SearchHit;
import com.tools0.source.Source;
import com.tools0.source.SourceAccessException;
import com.tools0.source.SourceCredentialRepository;
import com.tools0.source.SourceRepository;
import com.tools0.source.SyncCounts;
import com.tools0.source.SyncRun;
import com.tools0.source.SyncRunRepository;
import com.tools0.source.SyncService;
import com.tools0.source.drive.DriveTestSetup;
import com.tools0.source.figma.FakeFigma.Resp;
import com.tools0.web.StatusContributor.ComponentStatus;
import com.tools0.web.StatusContributor.State;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** The Figma connector with the real HTTP client against a fake Figma server and the real database. */
class FigmaSyncTest extends IntegrationTest {

    private static final Audience ANYONE = Audience.sharedOnly();
    private static final Instant NOW = Instant.parse("2026-11-20T08:00:00Z");
    private static final String LINK = "https://www.figma.com/design/KEY1/Checkout-redesign";

    @Autowired SyncService syncService;
    @Autowired DocumentStore store;
    @Autowired SourceRepository sources;
    @Autowired SourceCredentialRepository credentials;
    @Autowired SyncRunRepository runs;
    @Autowired KnowledgeSearch search;

    FakeFigma figma;
    FigmaConnection connection;
    FigmaConnector connector;

    @BeforeEach
    void setUp() throws IOException {
        figma = new FakeFigma();
        connection = new FigmaConnection(new TokenCipher(DriveTestSetup.ENCRYPTION_KEY), sources, credentials, store);
        connector = connector(NOW, 100_000);
        connection.connect(tenant.id(), "Asha Rao (asha@example.com)", FakeFigma.GOOD_TOKEN);

        figma.team("111", "Design team", "p1", "p2");
        figma.project("p1", "Mobile app", "KEY1");
        figma.project("p2", "Marketing site", "KEY2");
        FakeFigma.File checkout = figma.file("KEY1", "Checkout redesign", "2026-11-02T09:30:00Z",
                page("0:1", "Flows",
                        frame("1:2", "Payment step", text("1:3", "Pay securely with Klarna"), text("1:4", "Card number")),
                        frame("1:7", "Receipt", text("1:8", "Thanks for your order"))),
                page("0:2", "Archive", frame("2:1", "Old step", text("2:2", "Legacy wording"))));
        checkout.version = "100";
        checkout.editor = "Priya Nair";
        checkout.comments.add(new FakeFigma.Comment("c1", null, "Priya Nair", "Should the pay button be green?",
                "2026-11-02T10:00:00Z", null, "1:2"));
        checkout.comments.add(new FakeFigma.Comment("c2", "c1", "Asha Rao", "Yes, brand green.",
                "2026-11-02T11:00:00Z", null, null));
        checkout.comments.add(new FakeFigma.Comment("c3", null, "Ravi", "Typo in receipt fixed", "2026-11-01T10:00:00Z",
                "2026-11-01T12:00:00Z", null));
        figma.file("KEY2", "Landing page", "2026-11-03T09:30:00Z", page("0:1", "Home", frame("3:1", "Hero",
                text("3:2", "Websites that sell"))));
    }

    @AfterEach
    void stop() {
        figma.close();
    }

    private FigmaConnector connector(Instant now, int maxChars) {
        return new FigmaConnector(figma.client(), connection, store, runs, maxChars, Clock.fixed(now, ZoneOffset.UTC));
    }

    private long sourceId() {
        return connection.source(tenant.id()).orElseThrow().id();
    }

    private void chooseProject(String id, String name) {
        connection.addTeam(tenant.id(), "111", "Design team");
        FigmaSelection s = connection.selection(tenant.id());
        List<FigmaSelection.Project> projects = new java.util.ArrayList<>(s.projects());
        projects.add(new FigmaSelection.Project(id, name, "111"));
        connection.save(tenant.id(), new FigmaSelection(s.teams(), projects));
    }

    private SyncCounts sync() throws Exception {
        return connector.sync(tenant.id(), sourceId());
    }

    private Document read(String externalId) {
        long id = jdbc.sql("SELECT id FROM document WHERE tenant_id = :t AND external_id = :e")
                .param("t", tenant.id()).param("e", externalId).query(Long.class).single();
        return search.findById(tenant.id(), ANYONE, id).orElseThrow();
    }

    @Test
    void aChosenProjectsFilesAreIndexedAsSharedDocumentsWithLinksTextAndComments() throws Exception {
        chooseProject("p1", "Mobile app");

        assertThat(sync()).isEqualTo(new SyncCounts(2, 0, 0, 0, 0));

        assertThat(store.modifiedTimes(tenant.id(), sourceId())).containsOnlyKeys("file:KEY1", "comments:KEY1");
        assertThat(figma.tokensSeen).containsOnly(FakeFigma.GOOD_TOKEN);
        assertThat(figma.requests).contains("/v1/teams/111/projects", "/v1/projects/p1/files",
                "/v1/files/KEY1?depth=2", "/v1/files/KEY1?ids=1:2,1:7,2:1", "/v1/files/KEY1/comments",
                "/v1/files/KEY1/versions").doesNotContain("/v1/projects/p2/files");

        Document file = read("file:KEY1");
        assertThat(file.title()).isEqualTo("Checkout redesign");
        assertThat(file.url()).isEqualTo(LINK);
        assertThat(file.ownerName()).isEqualTo("Priya Nair");
        assertThat(file.modifiedAt()).isEqualTo(Instant.parse("2026-11-02T09:30:00Z"));
        assertThat(file.body()).contains("File: Checkout redesign", "Project: Mobile app", "Team: Design team",
                "Last modified: 2026-11-02 09:30 UTC by Priya Nair", "Link: " + LINK, "Pages: Flows, Archive",
                "Page: Flows\nLink: " + LINK + "?node-id=0-1",
                "Frame: Payment step\nLink: " + LINK + "?node-id=1-2\nPay securely with Klarna\nCard number",
                "Frame: Receipt", "Thanks for your order", "Frame: Old step", "Legacy wording")
                .doesNotContain("Truncated");

        Document comments = read("comments:KEY1");
        assertThat(comments.title()).isEqualTo("Comments: Checkout redesign");
        assertThat(comments.url()).isEqualTo(LINK);
        assertThat(comments.body()).contains("Comments: 2 threads, 1 open, 1 resolved",
                "[2026-11-02 10:00 UTC] Priya Nair (open): Should the pay button be green?",
                "Pinned to: " + LINK + "?node-id=1-2",
                "  Reply [2026-11-02 11:00 UTC] Asha Rao: Yes, brand green.",
                "[2026-11-01 10:00 UTC] Ravi (resolved 2026-11-01 12:00 UTC): Typo in receipt fixed");
        assertThat(comments.body().indexOf("Ravi")).isLessThan(comments.body().indexOf("Priya Nair (open)"));

        List<SearchHit> hits = search.search(tenant.id(), ANYONE, "klarna", 5).hits();
        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).sourceKind()).isEqualTo("FIGMA");
        assertThat(hits.get(0).url()).isEqualTo(LINK);
        assertThat(search.search(tenant.id(), ANYONE, "green", 5).hits()).extracting(SearchHit::title)
                .containsExactly("Comments: Checkout redesign");
    }

    @Test
    void anUnchangedFileIsNotReadAgainAndItsCommentsOnlyOnceADay() throws Exception {
        chooseProject("p1", "Mobile app");
        sync();
        figma.requests.clear();

        assertThat(sync()).isEqualTo(SyncCounts.NONE);
        assertThat(figma.requests).containsExactly("/v1/teams/111/projects", "/v1/projects/p1/files");

        // The next day the comments are read again (a new one arrived), the file still is not.
        figma.files.get("KEY1").comments.add(new FakeFigma.Comment("c9", null, "Lee", "Ship it on Friday",
                "2026-11-20T09:00:00Z", null, null));
        FigmaConnector tomorrow = connector(NOW.plusSeconds(86_400), 100_000);
        figma.requests.clear();
        assertThat(tomorrow.sync(tenant.id(), sourceId())).isEqualTo(new SyncCounts(0, 1, 0, 0, 0));
        assertThat(figma.requests).containsExactly("/v1/teams/111/projects", "/v1/projects/p1/files",
                "/v1/files/KEY1/comments");
        assertThat(read("comments:KEY1").body()).contains("Lee (open): Ship it on Friday");

        figma.requests.clear();
        assertThat(tomorrow.sync(tenant.id(), sourceId())).isEqualTo(SyncCounts.NONE);
        assertThat(figma.count("/v1/files/")).isZero();
    }

    @Test
    void aChangedFileIsReadAgainAndAFileThatLeavesTheProjectIsRemoved() throws Exception {
        chooseProject("p1", "Mobile app");
        chooseProject("p2", "Marketing site");
        assertThat(sync()).isEqualTo(new SyncCounts(3, 0, 0, 0, 0));

        FakeFigma.File checkout = figma.files.get("KEY1");
        checkout.lastModified = "2026-11-10T09:00:00Z";
        checkout.version = "101";
        checkout.pages = List.of(page("0:1", "Flows", frame("1:2", "Payment step", text("1:3", "Pay with Apple Pay"))));
        figma.projectFiles.get("p2").clear();
        figma.requests.clear();

        assertThat(sync()).isEqualTo(new SyncCounts(0, 1, 1, 0, 0));
        assertThat(figma.requests).contains("/v1/files/KEY1?depth=2").doesNotContain("/v1/files/KEY2?depth=2");
        assertThat(search.search(tenant.id(), ANYONE, "apple", 5).hits()).hasSize(1);
        assertThat(search.search(tenant.id(), ANYONE, "klarna", 5).hits()).isEmpty();
        assertThat(search.search(tenant.id(), ANYONE, "websites", 5).hits()).isEmpty();
        assertThat(store.versions(tenant.id(), sourceId()).get("file:KEY1")).isEqualTo("101;comments=2026-11-20");
    }

    @Test
    void aWholeTeamIncludesItsProjectsAndNewOnesAndRemovingTheTeamRemovesThem() throws Exception {
        connection.addTeam(tenant.id(), "111", "Design team");
        assertThat(connector.configured(tenant.id())).isFalse();
        connection.save(tenant.id(), new FigmaSelection(List.of(new FigmaSelection.Team("111", "Design team", true)),
                List.of()));
        assertThat(connector.configured(tenant.id())).isTrue();

        assertThat(sync().added()).isEqualTo(3);
        figma.project("p3", "Brand", "KEY3");
        figma.teamProjects.get("111").add("p3");
        figma.file("KEY3", "Logo kit", "2026-11-04T09:30:00Z", page("0:1", "Logos", frame("4:1", "Wordmark",
                text("4:2", "smallTech wordmark"))));
        assertThat(sync()).isEqualTo(new SyncCounts(1, 0, 0, 0, 0));

        connection.removeTeam(tenant.id(), "111");
        assertThat(sync().removed()).isEqualTo(4);
        assertThat(store.count(tenant.id(), sourceId())).isZero();
    }

    @Test
    void textOverTheCapIsCutAndTheCutIsRecordedInTheDocument() throws Exception {
        String words = "Onboarding copy line that repeats. ".repeat(10);
        FakeFigma.Node[] frames = new FakeFigma.Node[60];
        for (int i = 0; i < frames.length; i++) {
            frames[i] = frame("5:" + i, "Screen " + i, text("6:" + i, words + i));
        }
        figma.project("p1", "Mobile app", "BIG");
        figma.file("BIG", "Onboarding", "2026-11-05T09:30:00Z", page("0:1", "All", frames));
        chooseProject("p1", "Mobile app");

        FigmaConnector capped = connector(NOW, 3000);
        assertThat(capped.sync(tenant.id(), sourceId()).added()).isEqualTo(1);

        Document doc = read("file:BIG");
        assertThat(doc.body()).contains("Screen 0", "[Truncated: this file has more text than tools0 indexes (3,000 "
                + "characters). Open it in Figma for the rest.]").doesNotContain("Screen 59");
        assertThat(doc.body().length()).isLessThan(3000 + 600);
        // Text was fetched for the first batch only: the cap was reached before the second.
        assertThat(figma.count("/v1/files/BIG?ids=")).isEqualTo(1);
    }

    @Test
    void aRejectedTokenFailsTheRunWithTheReconnectMessageAndDeletesNothing() throws Exception {
        chooseProject("p1", "Mobile app");
        sync();

        for (int status : new int[] {401, 403}) {
            figma.acceptedToken = "figd_rotated";
            figma.rejectStatus = status;

            SyncRun run = syncService.run(tenant.id(), connector).orElseThrow();

            assertThat(run.status()).isEqualTo(SyncRun.FAILED);
            assertThat(run.error()).isEqualTo(HttpFigmaClient.REJECTED);
            assertThat(store.modifiedTimes(tenant.id(), sourceId())).containsOnlyKeys("file:KEY1", "comments:KEY1");
        }
    }

    @Test
    void aRejectedTokenWhileReadingAFileAlsoFailsTheRun() throws Exception {
        chooseProject("p1", "Mobile app");
        figma.broken.put("/v1/files/KEY1", Resp.of(403, "{\"status\":403,\"err\":\"Token expired\"}"));

        assertThatThrownBy(this::sync).isInstanceOf(SourceAccessException.class).hasMessage(HttpFigmaClient.REJECTED);
        assertThat(store.count(tenant.id(), sourceId())).isZero();
    }

    @Test
    void rateLimitsAreWaitedOutDuringASync() throws Exception {
        chooseProject("p1", "Mobile app");
        figma.next.add(new Resp(429, "{}", Map.of("Retry-After", "2")));
        figma.next.add(new Resp(429, "{}", Map.of("Retry-After", "5")));

        assertThat(sync()).isEqualTo(new SyncCounts(2, 0, 0, 0, 0));
        assertThat(figma.sleeps).containsExactly(2L, 5L);
    }

    @Test
    void aLongRateLimitStopsTheRunKeepsWhatWasReadAndSaysSo() throws Exception {
        chooseProject("p1", "Mobile app");
        chooseProject("p2", "Marketing site");
        figma.broken.put("/v1/files/KEY2", new Resp(429, "{}", Map.of("Retry-After", "3600")));

        SyncRun run = syncService.run(tenant.id(), connector).orElseThrow();

        assertThat(run.status()).isEqualTo(SyncRun.FAILED);
        assertThat(run.error()).contains("asks it to wait 60 minutes", "1 of 2 changed files were read");
        assertThat(store.modifiedTimes(tenant.id(), sourceId())).containsOnlyKeys("file:KEY1", "comments:KEY1");
        assertThat(figma.sleeps).isEmpty();
    }

    @Test
    void oneFileThatCannotBeReadIsCountedTheOthersIndexAndItsOldCopyIsKept() throws Exception {
        chooseProject("p1", "Mobile app");
        chooseProject("p2", "Marketing site");
        sync();
        figma.files.get("KEY2").lastModified = "2026-11-15T09:30:00Z";
        figma.files.get("KEY1").lastModified = "2026-11-15T09:30:00Z";
        figma.broken.put("/v1/files/KEY2", Resp.of(403, "{\"status\":403,\"err\":\"Forbidden\"}"));

        assertThat(sync()).isEqualTo(new SyncCounts(0, 1, 0, 0, 1));
        assertThat(store.modifiedTimes(tenant.id(), sourceId()))
                .containsOnlyKeys("file:KEY1", "comments:KEY1", "file:KEY2")
                .containsEntry("file:KEY2", Instant.parse("2026-11-03T09:30:00Z"));
    }

    @Test
    void aTeamThatCannotBeReadFailsTheRunNamingItAndDeletesNothing() throws Exception {
        chooseProject("p1", "Mobile app");
        sync();
        figma.teamNames.remove("111");

        SyncRun run = syncService.run(tenant.id(), connector).orElseThrow();

        assertThat(run.status()).isEqualTo(SyncRun.FAILED);
        assertThat(run.error()).contains("Could not read the Figma team \"Design team\"");
        assertThat(store.count(tenant.id(), sourceId())).isEqualTo(2);
    }

    @Test
    void disconnectingRemovesTheTokenAndTheDocumentsAndSyncingThenSaysSo() throws Exception {
        chooseProject("p1", "Mobile app");
        sync();

        connection.disconnect(tenant.id());

        assertThat(connection.credential(tenant.id())).isEmpty();
        assertThat(store.count(tenant.id(), sourceId())).isZero();
        assertThat(connector.configured(tenant.id())).isFalse();
        assertThatThrownBy(this::sync).isInstanceOf(SourceAccessException.class)
                .hasMessageContaining("Figma is not connected");
    }

    @Test
    void theSourceIsSharedAndTheStatusSaysWhatIsMissingAndHowMuchIsIndexed() throws Exception {
        Source source = connection.source(tenant.id()).orElseThrow();
        assertThat(source.kind()).isEqualTo("FIGMA");
        assertThat(source.visibility()).isEqualTo("SHARED");
        assertThat(connector.status(tenant.id())).isEqualTo(ComponentStatus.off("Figma", "connected, nothing chosen yet"));

        chooseProject("p1", "Mobile app");
        assertThat(connector.status(tenant.id()).detail()).contains("connected as Asha Rao", "waiting for first sync");
        syncService.run(tenant.id(), connector);
        assertThat(connector.status(tenant.id()).state()).isEqualTo(State.UP);
        assertThat(connector.status(tenant.id()).detail()).startsWith("2 documents, last sync ");

        connection.disconnect(tenant.id());
        assertThat(connector.status(tenant.id())).isEqualTo(
                ComponentStatus.off("Figma", "not connected — connect it on the Sources page"));
    }
}
