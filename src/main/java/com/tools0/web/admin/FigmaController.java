package com.tools0.web.admin;

import com.tools0.job.SyncNow;
import com.tools0.source.Source;
import com.tools0.source.SourceAccessException;
import com.tools0.source.SyncService;
import com.tools0.source.figma.FigmaClient;
import com.tools0.source.figma.FigmaClient.TeamProjects;
import com.tools0.source.figma.FigmaConnection;
import com.tools0.source.figma.FigmaConnector;
import com.tools0.source.figma.FigmaSelection;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.servlet.view.RedirectView;

/**
 * The form posts of the Figma section of the Sources page: connect (testing the token first), add or remove a
 * team by id, choose projects, check access, sync now, disconnect. The token is only ever read from the form,
 * tested, encrypted and stored; it is never shown again or logged.
 */
@Controller
public class FigmaController {

    private static final Logger log = LoggerFactory.getLogger(FigmaController.class);
    private static final String BASE = SourcesController.PAGE + "/figma";
    private static final String ANCHOR = FigmaPanel.ID;
    private static final int MAX_SECRET_CHARS = 300;
    /** A team id, or a team link such as https://www.figma.com/files/team/1234567890/... */
    private static final Pattern TEAM_IN_LINK = Pattern.compile("/team/(\\d{1,30})(?:\\D|$)");
    private static final Pattern TEAM_ID = Pattern.compile("\\d{1,30}");

    private final FigmaConnection figma;
    private final FigmaClient client;
    private final FigmaConnector connector;
    private final FigmaPanel panel;
    private final SyncService syncService;
    private final SyncNow syncNow;

    public FigmaController(FigmaConnection figma, FigmaClient client, FigmaConnector connector, FigmaPanel panel,
                           SyncService syncService, SyncNow syncNow) {
        this.figma = figma;
        this.client = client;
        this.connector = connector;
        this.panel = panel;
        this.syncService = syncService;
        this.syncNow = syncNow;
    }

    @PostMapping(BASE + "/connect")
    public RedirectView connect(AdminPrincipal admin, @RequestParam(name = "token", required = false) String token,
                                RedirectAttributes flash) {
        if (!figma.canStoreSecrets()) {
            return failed(flash, "Figma needs TOOLS0_ENCRYPTION_KEY to be set first. See the README.");
        }
        String secret = token == null ? "" : token.strip();
        if (secret.isEmpty() || secret.length() > MAX_SECRET_CHARS) {
            return failed(flash, "Paste your Figma personal access token first.");
        }
        FigmaClient.Me me;
        try {
            me = client.me(secret);
        } catch (SourceAccessException e) {
            return failed(flash, "Figma did not accept that token. Check it (and that it may read your user, files, "
                    + "comments and projects) and try again. Nothing was saved.");
        } catch (IOException | RuntimeException e) {
            log.warn("Figma could not be reached to test a token: {}", e.getClass().getSimpleName());
            return failed(flash, "Could not reach Figma to test the token. Try again in a moment. Nothing was saved.");
        }
        String name = firstNonBlank(me.handle(), me.email(), "a Figma account");
        if (me.email() != null && !me.email().isBlank() && !name.equals(me.email().strip())) {
            name = name + " (" + me.email().strip() + ")";
        }
        long tenantId = admin.tenantId();
        figma.connect(tenantId, name, secret);
        panel.forget(tenantId);
        flash.addFlashAttribute("notice", "Connected as " + name + ". Now add a team by its id.");
        return to();
    }

    @PostMapping(BASE + "/teams/add")
    public RedirectView addTeam(AdminPrincipal admin, @RequestParam(name = "team", required = false) String team,
                                RedirectAttributes flash) {
        long tenantId = admin.tenantId();
        if (figma.credential(tenantId).isEmpty()) {
            return failed(flash, "Connect Figma first.");
        }
        String teamId = teamId(team);
        if (teamId == null) {
            return failed(flash, "Enter a Figma team id (the number after /team/ in the team's link) or paste the "
                    + "team's link.");
        }
        FigmaSelection selection = figma.selection(tenantId);
        if (selection.teams().stream().noneMatch(t -> t.id().equals(teamId))
                && selection.teams().size() >= FigmaConnection.MAX_TEAMS) {
            return failed(flash, "At most " + FigmaConnection.MAX_TEAMS + " teams can be added.");
        }
        TeamProjects projects;
        try {
            projects = client.projects(figma.token(tenantId), teamId);
        } catch (SourceAccessException e) {
            return failed(flash, e.getMessage());
        } catch (IOException | RuntimeException e) {
            log.warn("Figma team check failed: {}", e.getClass().getSimpleName());
            return failed(flash, "Figma could not show team " + teamId + " to tools0 (" + e.getMessage()
                    + "). Check the id, and that the token's owner is a member of the team. Nothing was saved.");
        }
        String name = firstNonBlank(projects.teamName(), "Team " + teamId);
        figma.addTeam(tenantId, teamId, name);
        panel.forget(tenantId);
        flash.addFlashAttribute("notice", "Added " + name + " (" + projects.projects().size()
                + (projects.projects().size() == 1 ? " project" : " projects") + "). Now tick what to index.");
        return to();
    }

    @PostMapping(BASE + "/teams/remove")
    public RedirectView removeTeam(AdminPrincipal admin, @RequestParam(name = "id", required = false) String id,
                                   RedirectAttributes flash) {
        long tenantId = admin.tenantId();
        if (id == null || id.isBlank()) {
            return failed(flash, "Choose a team to remove.");
        }
        figma.removeTeam(tenantId, id.strip());
        panel.forget(tenantId);
        flash.addFlashAttribute("notice", "Team removed. Its files leave the answers at the next sync.");
        return to();
    }

    @PostMapping(BASE + "/projects")
    public RedirectView saveProjects(AdminPrincipal admin,
                                     @RequestParam(name = "choice", required = false) List<String> choice,
                                     RedirectAttributes flash) {
        long tenantId = admin.tenantId();
        if (figma.credential(tenantId).isEmpty()) {
            return failed(flash, "Connect Figma first.");
        }
        Set<String> wanted = choice == null ? Set.of() : Set.copyOf(choice);
        FigmaSelection current = figma.selection(tenantId);
        List<FigmaSelection.Team> teams = new ArrayList<>();
        List<FigmaSelection.Project> projects = new ArrayList<>();
        try {
            for (TeamProjects listed : panel.available(tenantId)) {
                Optional<FigmaSelection.Team> entered = current.teams().stream()
                        .filter(t -> t.id().equals(listed.teamId())).findFirst();
                if (entered.isEmpty()) {
                    continue;
                }
                teams.add(new FigmaSelection.Team(listed.teamId(), firstNonBlank(listed.teamName(), entered.get().name()),
                        wanted.contains("team:" + listed.teamId())));
                for (FigmaClient.Project project : listed.projects()) {
                    if (wanted.contains("project:" + project.id())) {
                        projects.add(new FigmaSelection.Project(project.id(), project.name(), listed.teamId()));
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            return failed(flash, "Could not ask Figma for the projects, so nothing was saved. Try again.");
        }
        // Teams Figma did not list this time stay entered, with their earlier choice.
        for (FigmaSelection.Team team : current.teams()) {
            if (teams.stream().noneMatch(t -> t.id().equals(team.id()))) {
                teams.add(team);
                current.projects().stream().filter(p -> team.id().equals(p.teamId())).forEach(projects::add);
            }
        }
        FigmaSelection saved = new FigmaSelection(teams, projects);
        figma.save(tenantId, saved);
        long whole = teams.stream().filter(FigmaSelection.Team::allProjects).count();
        flash.addFlashAttribute("notice", saved.isEmpty() ? "Nothing chosen. Nothing from Figma is indexed."
                : "Saved. " + (whole == 0 ? "" : whole + (whole == 1 ? " whole team" : " whole teams")
                        + (projects.isEmpty() ? "" : " and ")) + (projects.isEmpty() ? ""
                        : projects.size() + (projects.size() == 1 ? " project" : " projects"))
                        + " indexed at the next sync.");
        return to();
    }

    @PostMapping(BASE + "/check")
    public RedirectView check(AdminPrincipal admin, RedirectAttributes flash) {
        long tenantId = admin.tenantId();
        FigmaSelection selection = figma.selection(tenantId);
        if (figma.credential(tenantId).isEmpty() || selection.isEmpty()) {
            return failed(flash, "Connect Figma and choose a team or project first.");
        }
        try {
            String token = figma.token(tenantId);
            List<String> lines = new ArrayList<>();
            for (FigmaSelection.Team team : selection.teams()) {
                Set<String> chosen = new java.util.HashSet<>();
                selection.projects().stream().filter(p -> team.id().equals(p.teamId())).forEach(p -> chosen.add(p.id()));
                if (!team.allProjects() && chosen.isEmpty()) {
                    continue;
                }
                for (FigmaClient.Project project : client.projects(token, team.id()).projects()) {
                    if (team.allProjects() || chosen.contains(project.id())) {
                        int files = client.files(token, project.id()).size();
                        lines.add(project.name() + ": " + (files == 1 ? "1 file" : String.format("%,d files", files)));
                    }
                }
            }
            flash.addFlashAttribute("notice", lines.isEmpty() ? "The chosen teams have no projects tools0 can see."
                    : "tools0 can read " + String.join("; ", lines) + ".");
        } catch (SourceAccessException e) {
            return failed(flash, e.getMessage());
        } catch (IOException | RuntimeException e) {
            log.warn("Figma access check failed: {}", e.getClass().getSimpleName());
            return failed(flash, "Could not read from Figma (" + e.getMessage() + "). Try again in a moment.");
        }
        return to();
    }

    @PostMapping(BASE + "/sync")
    public RedirectView sync(AdminPrincipal admin, RedirectAttributes flash) {
        if (figma.credential(admin.tenantId()).isEmpty()) {
            return failed(flash, "Connect Figma first.");
        }
        syncNow.request(admin.tenantId(), connector).flash(flash, "A Figma sync is already running.");
        return to();
    }

    @PostMapping(BASE + "/disconnect")
    public RedirectView disconnect(AdminPrincipal admin, RedirectAttributes flash) {
        long tenantId = admin.tenantId();
        Optional<Source> source = figma.source(tenantId);
        if (source.isPresent() && syncService.isRunning(tenantId, source.get().id())) {
            return failed(flash, "A sync is running. Disconnect when it has finished.");
        }
        figma.disconnect(tenantId);
        panel.forget(tenantId);
        flash.addFlashAttribute("notice", "Figma disconnected. Its files no longer appear in answers.");
        return to();
    }

    /** The team id from what the admin typed: the id itself, or a team link. Null when there is none. */
    static String teamId(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.strip();
        if (value.length() > 500) {
            return null;
        }
        if (TEAM_ID.matcher(value).matches()) {
            return value;
        }
        Matcher m = TEAM_IN_LINK.matcher(value);
        return m.find() ? m.group(1) : null;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.strip();
            }
        }
        return "";
    }

    private static RedirectView failed(RedirectAttributes flash, String message) {
        flash.addFlashAttribute("error", message);
        return to();
    }

    private static RedirectView to() {
        RedirectView view = new RedirectView(SourcesController.PAGE + "#" + ANCHOR, true);
        view.setExpandUriTemplateVariables(false);
        view.setExposeModelAttributes(false);
        return view;
    }
}
