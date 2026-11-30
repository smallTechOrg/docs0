package com.tools0.mcp;

import com.google.gson.JsonObject;
import com.tools0.action.ActionService;
import com.tools0.source.SourceAccessException;
import com.tools0.source.linear.LinearClient;
import com.tools0.source.linear.LinearConnection;
import com.tools0.source.linear.LinearTeam;
import com.tools0.source.trello.TrelloBoard;
import com.tools0.source.trello.TrelloClient;
import com.tools0.source.trello.TrelloConnection;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Linear and Trello over MCP: look up where things can go, and create issues and cards. The create tools change
 * something in the tool, so they are announced with {@code readOnlyHint: false}; the calling agent (Zer0) asks the
 * person to confirm before it calls them. tools0 runs a create call as soon as it arrives.
 */
@Component
public class ToolActions {

    private static final Logger log = LoggerFactory.getLogger(ToolActions.class);
    static final int MAX_TITLE = 250;
    static final int MAX_DESCRIPTION = 20_000;
    static final int MAX_BOARDS = 30;

    private final LinearConnection linearConnection;
    private final LinearClient linear;
    private final TrelloConnection trelloConnection;
    private final TrelloClient trello;

    public ToolActions(LinearConnection linearConnection, LinearClient linear, TrelloConnection trelloConnection,
            TrelloClient trello) {
        this.linearConnection = linearConnection;
        this.linear = linear;
        this.trelloConnection = trelloConnection;
        this.trello = trello;
    }

    static final java.util.Set<String> NAMES = java.util.Set.of("linear_list_teams", "linear_create_issue",
            "trello_list_boards", "trello_create_card");

    public List<Map<String, Object>> definitions() {
        return List.of(
                DocsTools.tool("linear_list_teams", "List the Linear teams an issue can be created in (id, key, name).",
                        DocsTools.obj(), List.of(), true),
                DocsTools.tool("linear_create_issue", "Create an issue in Linear. Changes Linear: only call it after the "
                                + "person has said what to create.",
                        DocsTools.obj("team", DocsTools.obj("type", "string", "description", "Team id, key (e.g. ENG) or name"),
                                "title", DocsTools.obj("type", "string"),
                                "description", DocsTools.obj("type", "string", "description", "Markdown"),
                                "priority", DocsTools.obj("type", "string", "enum", List.of("urgent", "high", "medium", "low"))),
                        List.of("team", "title"), false),
                DocsTools.tool("trello_list_boards", "List the Trello boards and their lists a card can be added to.",
                        DocsTools.obj(), List.of(), true),
                DocsTools.tool("trello_create_card", "Create a card on a Trello list. Changes Trello: only call it after "
                                + "the person has said what to create.",
                        DocsTools.obj("board", DocsTools.obj("type", "string", "description", "Board id or name"),
                                "list", DocsTools.obj("type", "string", "description", "List id or name on that board"),
                                "title", DocsTools.obj("type", "string"),
                                "description", DocsTools.obj("type", "string")),
                        List.of("board", "list", "title"), false));
    }

    DocsTools.Outcome call(long tenantId, String name, JsonObject args) {
        try {
            return switch (name) {
                case "linear_list_teams" -> DocsTools.Outcome.ok(DocsTools.obj("teams", linearTeams(tenantId).stream()
                        .map(t -> DocsTools.obj("id", t.id(), "key", t.key(), "name", t.name())).toList()));
                case "linear_create_issue" -> createIssue(tenantId, args);
                case "trello_list_boards" -> trelloBoards(tenantId);
                case "trello_create_card" -> createCard(tenantId, args);
                default -> DocsTools.Outcome.fail("Unknown tool: " + name);
            };
        } catch (NotConnected e) {
            return DocsTools.Outcome.fail(e.getMessage());
        } catch (SourceAccessException e) {
            return DocsTools.Outcome.fail(e.getMessage());
        } catch (IOException e) {
            log.warn("Tool action {} failed for tenant {}: {}", name, tenantId, e.getClass().getSimpleName());
            return DocsTools.Outcome.fail((name.startsWith("linear") ? "Linear" : "Trello")
                    + " did not accept the request: " + e.getMessage());
        }
    }

    static final class NotConnected extends RuntimeException {
        NotConnected(String tool) {
            super(tool + " is not connected in tools0. An admin can connect it on tools0's Sources page.");
        }
    }

    private String linearKey(long tenantId) throws IOException {
        if (linearConnection.credential(tenantId).isEmpty()) {
            throw new NotConnected("Linear");
        }
        return linearConnection.apiKey(tenantId);
    }

    private TrelloConnection.Credentials trelloCredentials(long tenantId) throws IOException {
        if (trelloConnection.credential(tenantId).isEmpty()) {
            throw new NotConnected("Trello");
        }
        return trelloConnection.credentials(tenantId);
    }

    private List<LinearTeam> linearTeams(long tenantId) throws IOException {
        return linear.teams(linearKey(tenantId));
    }

    private DocsTools.Outcome createIssue(long tenantId, JsonObject args) throws IOException {
        String key = linearKey(tenantId);
        String teamRef = required(args, "team", 200);
        String title = required(args, "title", MAX_TITLE);
        String description = optional(args, "description", MAX_DESCRIPTION);
        Optional<LinearTeam> team = match(linear.teams(key), teamRef, LinearTeam::id, LinearTeam::key, LinearTeam::name);
        if (team.isEmpty()) {
            return DocsTools.Outcome.fail("No Linear team matches '" + teamRef + "'. Use linear_list_teams.");
        }
        LinearClient.Created issue = linear.createIssue(key, team.get().id(), title, description,
                ActionService.priorityNumber(DocsTools.text(args, "priority")));
        log.info("Linear issue {} created for tenant {} over MCP", issue.identifier(), tenantId);
        return DocsTools.Outcome.ok(DocsTools.obj("created", true, "identifier", issue.identifier(), "url", issue.url(),
                "team", team.get().name(), "title", title));
    }

    private DocsTools.Outcome trelloBoards(long tenantId) throws IOException {
        TrelloConnection.Credentials c = trelloCredentials(tenantId);
        List<Map<String, Object>> out = new ArrayList<>();
        List<TrelloBoard> boards = trello.boards(c.key(), c.token());
        for (TrelloBoard b : boards.subList(0, Math.min(MAX_BOARDS, boards.size()))) {
            List<Map<String, Object>> lists = trello.lists(c.key(), c.token(), b.id()).stream()
                    .map(l -> DocsTools.obj("id", l.id(), "name", l.name())).toList();
            out.add(DocsTools.obj("id", b.id(), "name", b.name(), "lists", lists));
        }
        return DocsTools.Outcome.ok(DocsTools.obj("boards", out));
    }

    private DocsTools.Outcome createCard(long tenantId, JsonObject args) throws IOException {
        TrelloConnection.Credentials c = trelloCredentials(tenantId);
        String boardRef = required(args, "board", 200);
        String listRef = required(args, "list", 200);
        String title = required(args, "title", MAX_TITLE);
        String description = optional(args, "description", MAX_DESCRIPTION);
        Optional<TrelloBoard> board = match(trello.boards(c.key(), c.token()), boardRef, TrelloBoard::id,
                TrelloBoard::name, TrelloBoard::name);
        if (board.isEmpty()) {
            return DocsTools.Outcome.fail("No Trello board matches '" + boardRef + "'. Use trello_list_boards.");
        }
        Optional<TrelloClient.BoardList> list = match(trello.lists(c.key(), c.token(), board.get().id()), listRef,
                TrelloClient.BoardList::id, TrelloClient.BoardList::name, TrelloClient.BoardList::name);
        if (list.isEmpty()) {
            return DocsTools.Outcome.fail("No list '" + listRef + "' on board " + board.get().name()
                    + ". Use trello_list_boards.");
        }
        TrelloClient.CreatedCard card = trello.createCard(c.key(), c.token(), list.get().id(), title,
                description == null ? "" : description);
        log.info("Trello card created for tenant {} over MCP", tenantId);
        return DocsTools.Outcome.ok(DocsTools.obj("created", true, "url", card.url(), "board", board.get().name(),
                "list", list.get().name(), "title", title));
    }

    /** The one item whose id, key or name equals the reference (names ignore case); empty when none or several. */
    @SafeVarargs
    static <T> Optional<T> match(List<T> items, String ref, java.util.function.Function<T, String>... fields) {
        String wanted = ref.strip().toLowerCase(Locale.ROOT);
        for (java.util.function.Function<T, String> field : fields) {
            List<T> hits = items.stream()
                    .filter(i -> field.apply(i) != null && field.apply(i).strip().toLowerCase(Locale.ROOT).equals(wanted))
                    .toList();
            if (hits.size() == 1) {
                return Optional.of(hits.get(0));
            }
        }
        return Optional.empty();
    }

    private static String required(JsonObject args, String field, int max) {
        String v = DocsTools.text(args, field);
        if (v == null || v.isBlank()) {
            throw new DocsTools.BadArgument(field + " is required");
        }
        if (v.length() > max) {
            throw new DocsTools.BadArgument(field + " is longer than " + max + " characters");
        }
        return v.strip();
    }

    private static String optional(JsonObject args, String field, int max) {
        String v = DocsTools.text(args, field);
        if (v != null && v.length() > max) {
            throw new DocsTools.BadArgument(field + " is longer than " + max + " characters");
        }
        return v == null || v.isBlank() ? null : v.strip();
    }
}
