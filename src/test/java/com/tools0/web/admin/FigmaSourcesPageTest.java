package com.tools0.web.admin;

import static com.tools0.source.figma.FakeFigma.Node.frame;
import static com.tools0.source.figma.FakeFigma.Node.text;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tools0.IntegrationTest;
import com.tools0.knowledge.Audience;
import com.tools0.knowledge.KnowledgeSearch;
import com.tools0.source.SyncService;
import com.tools0.source.figma.FakeFigma;
import com.tools0.source.figma.FigmaClient;
import com.tools0.source.figma.FigmaConnection;
import com.tools0.source.figma.FigmaConnector;
import com.tools0.source.figma.FigmaSelection;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** The Figma section of the Sources page, with the real Figma client talking to a fake Figma server. */
@AutoConfigureMockMvc
@Import(FigmaSourcesPageTest.FakeFigmaConfig.class)
@TestPropertySource(properties = "tools0.encryption-key=dG9vbHMwLXRlc3Qta2V5LTMyLWJ5dGVzLWxvbmchISE=")
class FigmaSourcesPageTest extends IntegrationTest {

    static final FakeFigma FIGMA;

    static {
        try {
            FIGMA = new FakeFigma();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @TestConfiguration
    static class FakeFigmaConfig {
        @Bean
        @Primary
        FigmaClient fakeFigmaServerClient() {
            return FIGMA.client();
        }
    }

    @Autowired MockMvc mvc;
    @Autowired FigmaConnection figma;
    @Autowired FigmaConnector connector;
    @Autowired SyncService syncService;
    @Autowired KnowledgeSearch search;
    @Autowired FigmaPanel panel;

    MockHttpSession session;

    @BeforeEach
    void setUp() {
        FIGMA.reset();
        FIGMA.team("1234567890", "Design team", "p1", "p2");
        FIGMA.project("p1", "Mobile app", "KEY1");
        FIGMA.project("p2", "Marketing site");
        FIGMA.file("KEY1", "Checkout redesign", "2026-11-02T09:30:00Z",
                FakeFigma.Node.page("0:1", "Flows", frame("1:2", "Payment step", text("1:3", "Pay securely with Klarna"))));
        panel.forget(tenant.id());
        session = new MockHttpSession();
    }

    @AfterEach
    void letSyncsFinish() {
        await().atMost(15, TimeUnit.SECONDS).until(() ->
                figma.source(tenant.id()).map(s -> !syncService.isRunning(tenant.id(), s.id())).orElse(true));
    }

    @Test
    void notConnectedShowsTheStepsATokenFieldAndTheJumpLink() throws Exception {
        String html = page("/admin/sources");

        assertThat(html).contains("id=\"figma-not-connected\"", "Personal access tokens", "file content",
                "<input type=\"password\" name=\"token\"", "action=\"/admin/sources/figma/connect\"", "href=\"#figma\"",
                "100,000");
        assertThat(html).doesNotContain("id=\"figma-connected\"");
        assertThat(FIGMA.requests).isEmpty();
    }

    @Test
    void aTokenFigmaRejectsIsNotStoredAndTheAdminIsToldSo() throws Exception {
        MvcResult result = mvc.perform(form("/admin/sources/figma/connect").param("token", "figd_wrong"))
                .andExpect(status().isFound()).andExpect(redirectedUrl("/admin/sources#figma")).andReturn();

        assertThat(follow(result)).contains("Figma did not accept that token", "Nothing was saved",
                "id=\"figma-not-connected\"").doesNotContain("figd_wrong");
        assertThat(credentialRows()).isZero();
    }

    @Test
    void aValidTokenIsStoredEncryptedAndThenTeamsAreAddedByIdOrLink() throws Exception {
        String html = follow(mvc.perform(form("/admin/sources/figma/connect").param("token", " " + FakeFigma.GOOD_TOKEN + " "))
                .andExpect(status().isFound()).andReturn());

        assertThat(credentialRows()).isEqualTo(1);
        String stored = jdbc.sql("SELECT CAST(source_credential AS text) FROM source_credential").query(String.class).single();
        assertThat(stored).doesNotContain(FakeFigma.GOOD_TOKEN).doesNotContain("GOOD_SECRET");
        assertThat(figma.token(tenant.id())).isEqualTo(FakeFigma.GOOD_TOKEN);
        assertThat(html).contains("id=\"figma-connected\"", "Connected as <b>Asha Rao (asha@example.com)</b>",
                "No team yet", "action=\"/admin/sources/figma/teams/add\"").doesNotContain(FakeFigma.GOOD_TOKEN)
                .doesNotContain("id=\"figma-choices\"");

        String added = follow(mvc.perform(form("/admin/sources/figma/teams/add")
                .param("team", "https://www.figma.com/files/team/1234567890/all-projects?fuid=1")).andReturn());
        assertThat(added).contains("Added Design team (2 projects). Now tick what to index.", "id=\"figma-choices\"",
                "value=\"team:1234567890\"", "Every project of Design team, new ones too", "value=\"project:p1\"",
                "Mobile app", "Marketing site", "team 1234567890");

        assertThat(follow(mvc.perform(form("/admin/sources/figma/teams/add").param("team", "999")).andReturn()))
                .contains("Figma could not show team 999 to tools0", "Nothing was saved");
        assertThat(follow(mvc.perform(form("/admin/sources/figma/teams/add").param("team", "design")).andReturn()))
                .contains("Enter a Figma team id");
        assertThat(figma.selection(tenant.id()).teams()).extracting(FigmaSelection.Team::id).containsExactly("1234567890");
    }

    @Test
    void choosingAProjectThenSyncNowIndexesItAndCheckAccessCountsFiles() throws Exception {
        connectWithTeam();

        String saved = follow(mvc.perform(form("/admin/sources/figma/projects").param("choice", "project:p1")
                .param("choice", "project:not-listed")).andReturn());
        assertThat(saved).contains("Saved. 1 project indexed at the next sync.");
        assertThat(figma.selection(tenant.id()).projects())
                .containsExactly(new FigmaSelection.Project("p1", "Mobile app", "1234567890"));

        assertThat(follow(mvc.perform(form("/admin/sources/figma/check")).andReturn()))
                .contains("tools0 can read Mobile app: 1 file.");

        mvc.perform(form("/admin/sources/figma/sync")).andExpect(status().isFound())
                .andExpect(redirectedUrl("/admin/sources#figma"));
        await().atMost(15, TimeUnit.SECONDS).until(() ->
                !syncService.isRunning(tenant.id(), figma.source(tenant.id()).orElseThrow().id()));

        String html = page("/admin/sources");
        assertThat(html).contains("<span>1</span> added", "Complete", "<span>1</span> documents indexed");
        String counts = html.substring(html.indexOf("id=\"kind-counts\""), html.indexOf("id=\"drive\""));
        assertThat(counts).contains("<td>Figma</td><td>1</td>");
        assertThat(search.search(tenant.id(), Audience.sharedOnly(), "klarna", 5).hits()).hasSize(1);

        String whole = follow(mvc.perform(form("/admin/sources/figma/projects").param("choice", "team:1234567890"))
                .andReturn());
        assertThat(whole).contains("Saved. 1 whole team indexed at the next sync.");
    }

    @Test
    void removingATeamDropsItsProjectsAndDisconnectAsksFirst() throws Exception {
        connectWithTeam();
        mvc.perform(form("/admin/sources/figma/projects").param("choice", "project:p1")).andReturn();
        syncService.run(tenant.id(), connector);
        assertThat(search.count(tenant.id())).isEqualTo(1);

        follow(mvc.perform(form("/admin/sources/figma/teams/remove").param("id", "1234567890")).andReturn());
        assertThat(figma.selection(tenant.id())).isEqualTo(FigmaSelection.NONE);

        String ask = page("/admin/sources?confirm=figma");
        assertThat(ask).contains("id=\"figma-confirm-disconnect\"", "Disconnect Figma?",
                "action=\"/admin/sources/figma/disconnect\"");
        MvcResult done = mvc.perform(form("/admin/sources/figma/disconnect")).andExpect(status().isFound()).andReturn();

        assertThat(credentialRows()).isZero();
        assertThat(search.count(tenant.id())).isZero();
        assertThat(follow(done)).contains("Figma disconnected.", "id=\"figma-not-connected\"");
    }

    @Test
    void theStatusPageListsFigma() throws Exception {
        String html = mvc.perform(get("/")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat(html).contains("Figma", "not connected");
    }

    @Test
    void everyPostNeedsTheCsrfTokenAndEveryFormCarriesIt() throws Exception {
        String csrf = csrf();
        for (String path : List.of("/admin/sources/figma/connect", "/admin/sources/figma/teams/add",
                "/admin/sources/figma/teams/remove", "/admin/sources/figma/projects", "/admin/sources/figma/check",
                "/admin/sources/figma/sync", "/admin/sources/figma/disconnect")) {
            mvc.perform(post(path).session(session).param("token", FakeFigma.GOOD_TOKEN)).andExpect(status().isForbidden());
            mvc.perform(post(path).session(session).param("_csrf", "wrong").param("token", FakeFigma.GOOD_TOKEN))
                    .andExpect(status().isForbidden());
        }
        assertThat(credentialRows()).isZero();
        assertThat(FIGMA.requests).isEmpty();

        connectWithTeam();
        String html = page("/admin/sources?confirm=figma");
        int forms = html.split("<form ", -1).length - 1;
        int tokens = html.split("name=\"_csrf\" value=\"" + csrf + "\"", -1).length - 1;
        assertThat(tokens).isEqualTo(forms);
    }

    // --- helpers --------------------------------------------------------------------------

    private void connectWithTeam() {
        figma.connect(tenant.id(), "Asha Rao", FakeFigma.GOOD_TOKEN);
        figma.addTeam(tenant.id(), "1234567890", "Design team");
    }

    private String page(String url) throws Exception {
        return mvc.perform(get(java.net.URI.create(url)).session(session)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private String follow(MvcResult redirect) throws Exception {
        String location = redirect.getResponse().getRedirectedUrl();
        return page(location.contains("#") ? location.substring(0, location.indexOf('#')) : location);
    }

    private String csrf() throws Exception {
        page("/admin/sources");
        return (String) session.getAttribute("tools0.csrf");
    }

    private MockHttpServletRequestBuilder form(String path) throws Exception {
        return post(path).session(session).param("_csrf", csrf());
    }

    private long credentialRows() {
        return jdbc.sql("SELECT count(*) FROM source_credential").query(Long.class).single();
    }
}
