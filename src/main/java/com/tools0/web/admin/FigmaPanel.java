package com.tools0.web.admin;

import com.tools0.knowledge.DocumentStore;
import com.tools0.source.SourceAccessException;
import com.tools0.source.SourceCredential;
import com.tools0.source.SyncRun;
import com.tools0.source.SyncRunRepository;
import com.tools0.source.SyncService;
import com.tools0.source.figma.FigmaClient;
import com.tools0.source.figma.FigmaClient.TeamProjects;
import com.tools0.source.figma.FigmaConnection;
import com.tools0.source.figma.FigmaConnector;
import com.tools0.source.figma.FigmaSelection;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.ui.Model;

/**
 * What the Sources page shows for Figma: whether a token is stored (never the token), the teams the admin
 * entered, the projects of those teams to tick (asked of Figma, then remembered briefly because the page
 * reloads itself during a sync), and the sync log.
 */
@Component
public class FigmaPanel {

    public static final String ID = "figma";

    /** An entered team. */
    public record TeamRow(String id, String name) {}

    /**
     * One line of the checklist: {@code team:<id>} for "every project of this team" or {@code project:<id>}.
     * {@code indent} marks a project under its team.
     */
    public record Choice(String value, String label, boolean checked, boolean indent) {}

    /** The section. {@code state} is setup, disconnected or connected; {@code choices} is null when Figma could not be asked. */
    public record Panel(String state, String account, boolean confirmDisconnect, boolean syncRunning, long documents,
                        List<TeamRow> teams, List<Choice> choices, String listError, int maxChars,
                        List<SourcesController.RunRow> runs) {}

    private static final Logger log = LoggerFactory.getLogger(FigmaPanel.class);
    private static final Duration KEEP = Duration.ofMinutes(2);
    private static final int RECENT_RUNS = 5;

    private record Cached(List<TeamProjects> teams, Instant at) {}

    private final FigmaConnection connection;
    private final FigmaClient client;
    private final FigmaConnector connector;
    private final SyncService syncService;
    private final SyncRunRepository runs;
    private final DocumentStore documents;
    private final Map<Long, Cached> cache = new ConcurrentHashMap<>();

    public FigmaPanel(FigmaConnection connection, FigmaClient client, FigmaConnector connector,
                      SyncService syncService, SyncRunRepository runs, DocumentStore documents) {
        this.connection = connection;
        this.client = client;
        this.connector = connector;
        this.syncService = syncService;
        this.runs = runs;
        this.documents = documents;
    }

    public void addTo(Model model, long tenantId, String confirmDisconnect) {
        model.addAttribute("figma", panel(tenantId, ID.equals(confirmDisconnect)));
    }

    /** The projects of every entered team, as Figma lists them, remembered for a couple of minutes. */
    List<TeamProjects> available(long tenantId) throws IOException {
        Cached cached = cache.get(tenantId);
        if (cached != null && cached.at().plus(KEEP).isAfter(Instant.now())) {
            return cached.teams();
        }
        String token = connection.token(tenantId);
        List<TeamProjects> teams = new ArrayList<>();
        for (FigmaSelection.Team team : connection.selection(tenantId).teams()) {
            teams.add(client.projects(token, team.id()));
        }
        cache.put(tenantId, new Cached(List.copyOf(teams), Instant.now()));
        return teams;
    }

    void forget(long tenantId) {
        cache.remove(tenantId);
    }

    private Panel panel(long tenantId, boolean confirm) {
        int maxChars = connector.maxChars();
        if (!connection.canStoreSecrets()) {
            return new Panel("setup", null, false, false, 0, List.of(), null, null, maxChars, List.of());
        }
        Optional<SourceCredential> credential = connection.credential(tenantId);
        if (credential.isEmpty()) {
            return new Panel("disconnected", null, false, false, 0, List.of(), null, null, maxChars, List.of());
        }
        long sourceId = credential.get().sourceId();
        FigmaSelection selection = connection.selection(tenantId);
        List<TeamRow> teams = selection.teams().stream()
                .map(t -> new TeamRow(t.id(), t.name() == null || t.name().isBlank() ? "Team " + t.id() : t.name()))
                .toList();
        List<Choice> choices = null;
        String error = null;
        try {
            Set<String> allOf = selection.teams().stream().filter(FigmaSelection.Team::allProjects)
                    .map(FigmaSelection.Team::id).collect(Collectors.toSet());
            Set<String> chosen = selection.projects().stream().map(FigmaSelection.Project::id).collect(Collectors.toSet());
            choices = new ArrayList<>();
            for (TeamProjects team : available(tenantId)) {
                String name = team.teamName() == null || team.teamName().isBlank() ? "Team " + team.teamId() : team.teamName();
                choices.add(new Choice("team:" + team.teamId(), "Every project of " + name + ", new ones too",
                        allOf.contains(team.teamId()), false));
                for (FigmaClient.Project project : team.projects()) {
                    choices.add(new Choice("project:" + project.id(), project.name(), chosen.contains(project.id()), true));
                }
            }
        } catch (IOException | RuntimeException e) {
            choices = null;
            error = describe(e);
        }
        boolean running = syncService.isRunning(tenantId, sourceId);
        List<SourcesController.RunRow> rows = new ArrayList<>();
        for (SyncRun run : runs.recent(tenantId, sourceId, RECENT_RUNS)) {
            rows.add(SourcesController.runRow(run, running && rows.isEmpty()));
        }
        return new Panel("connected", credential.get().accountName(), confirm, running,
                documents.count(tenantId, sourceId), teams, choices, error, maxChars, rows);
    }

    private static String describe(Exception e) {
        if (e instanceof SourceAccessException) {
            return e.getMessage();
        }
        log.warn("Could not ask Figma for the Sources page: {}", e.getClass().getSimpleName());
        return "Figma could not list the projects of a team (" + e.getMessage() + "). Check the team ids, or try "
                + "again in a moment.";
    }
}
