package com.tools0.source.figma;

import com.tools0.source.SourceAccessException;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.LongConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * {@link FigmaClient} on Figma's REST API (https://developers.figma.com/docs/rest-api/). A personal
 * access token goes in the {@code X-Figma-Token} header. The token is never logged and never part of an
 * exception message. Rate limits (429 with Retry-After) and short server errors are waited out a few
 * times, then the call fails; a Retry-After longer than {@value #MAX_WAIT_SECONDS} seconds fails at once.
 *
 * <p>All HTTP paths and JSON field names of Figma live in this one class. They follow the published
 * reference; see the "mapping" comments if a real run shows a difference.
 */
@Component
public class HttpFigmaClient implements FigmaClient {

    public static final String BASE_URL = "https://api.figma.com";
    public static final String REJECTED =
            "Figma rejected the access token (it may have expired). Reconnect Figma on the Sources page.";
    public static final String MISSING_SCOPE = "The Figma access token is missing a permission tools0 needs. Make a "
            + "new token with read access to files, comments, projects and your user, then reconnect Figma on the "
            + "Sources page.";

    static final int MAX_RETRIES = 4;
    static final long MAX_WAIT_SECONDS = 60;
    /** Node ids per {@code ids=} request; keeps the URL short. */
    static final int IDS_PER_CALL = 50;
    private static final long DEFAULT_WAIT_SECONDS = 5;

    private static final Logger log = LoggerFactory.getLogger(HttpFigmaClient.class);
    private static final Gson GSON = new Gson();

    private final String baseUrl;
    private final LongConsumer sleeper;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

    @Autowired
    public HttpFigmaClient(@Value("${tools0.figma.api-url:" + BASE_URL + "}") String baseUrl) {
        this(baseUrl, HttpFigmaClient::sleepSeconds);
    }

    /** For tests: another base URL, and a sleeper that is told how many seconds to wait. */
    public HttpFigmaClient(String baseUrl, LongConsumer sleeper) {
        String url = baseUrl == null || baseUrl.isBlank() ? BASE_URL : baseUrl.strip();
        this.baseUrl = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        this.sleeper = sleeper;
    }

    /** mapping: GET /v1/me -> {id, email, handle, img_url}. */
    @Override
    public Me me(String token) throws IOException {
        JsonObject me = object(call(token, "/v1/me", false));
        return new Me(text(me, "handle"), text(me, "email"));
    }

    /** mapping: GET /v1/teams/:team_id/projects -> {name, projects: [{id, name}]}. */
    @Override
    public TeamProjects projects(String token, String teamId) throws IOException {
        JsonObject reply = object(call(token, "/v1/teams/" + encode(teamId) + "/projects", false));
        List<Project> projects = new ArrayList<>();
        for (JsonObject p : objects(reply, "projects")) {
            String id = text(p, "id");
            if (id != null) {
                projects.add(new Project(id, text(p, "name")));
            }
        }
        return new TeamProjects(teamId, text(reply, "name"), projects);
    }

    /** mapping: GET /v1/projects/:project_id/files -> {name, files: [{key, name, thumbnail_url, last_modified}]}. */
    @Override
    public List<FileSummary> files(String token, String projectId) throws IOException {
        JsonObject reply = object(call(token, "/v1/projects/" + encode(projectId) + "/files", false));
        List<FileSummary> files = new ArrayList<>();
        for (JsonObject f : objects(reply, "files")) {
            String key = text(f, "key");
            if (key != null) {
                files.add(new FileSummary(key, text(f, "name"), instant(f, "last_modified")));
            }
        }
        return files;
    }

    /**
     * mapping: GET /v1/files/:key?depth=2 -> {name, lastModified, version, editorType, document: {children:
     * [CANVAS {id, name, children: [{id, name, type, characters?}]}]}}. Depth 2 stops at the top-level nodes.
     */
    @Override
    public FileTree file(String token, String fileKey) throws IOException {
        JsonObject reply = object(call(token, "/v1/files/" + encode(fileKey) + "?depth=2", false));
        List<Page> pages = new ArrayList<>();
        for (JsonObject canvas : objects(object(reply.get("document")), "children")) {
            List<Frame> frames = new ArrayList<>();
            for (JsonObject node : objects(canvas, "children")) {
                String id = text(node, "id");
                if (id == null) {
                    continue;
                }
                String characters = text(node, "characters");
                frames.add(new Frame(id, text(node, "name"), text(node, "type"),
                        characters == null || characters.isBlank() ? List.of() : List.of(characters)));
            }
            pages.add(new Page(text(canvas, "id"), text(canvas, "name"), frames));
        }
        return new FileTree(fileKey, text(reply, "name"), instant(reply, "lastModified"), text(reply, "version"),
                text(reply, "editorType"), pages);
    }

    /**
     * mapping: GET /v1/files/:key?ids=a,b -> the document trimmed to those nodes, each with its whole subtree.
     * Text is every {@code characters} field (TEXT nodes, and stickies and shapes in FigJam).
     */
    @Override
    public Map<String, List<String>> texts(String token, String fileKey, List<String> nodeIds) throws IOException {
        Map<String, List<String>> result = new LinkedHashMap<>();
        for (int from = 0; from < nodeIds.size(); from += IDS_PER_CALL) {
            List<String> batch = nodeIds.subList(from, Math.min(nodeIds.size(), from + IDS_PER_CALL));
            String ids = encode(String.join(",", batch));
            JsonObject reply = object(call(token, "/v1/files/" + encode(fileKey) + "?ids=" + ids, false));
            collect(object(reply.get("document")), new HashSet<>(batch), result);
        }
        return result;
    }

    /** Finds the wanted nodes anywhere in the trimmed tree and gathers the text under each. */
    private static void collect(JsonObject node, Set<String> wanted, Map<String, List<String>> result) {
        if (node == null) {
            return;
        }
        String id = text(node, "id");
        if (id != null && wanted.contains(id)) {
            List<String> texts = new ArrayList<>();
            gather(node, texts, 0);
            result.put(id, texts);
            return;
        }
        for (JsonObject child : objects(node, "children")) {
            collect(child, wanted, result);
        }
    }

    private static void gather(JsonObject node, List<String> texts, int depth) {
        if (depth > 200) {
            return;
        }
        String characters = text(node, "characters");
        if (characters != null && !characters.isBlank()) {
            texts.add(characters);
        }
        for (JsonObject child : objects(node, "children")) {
            gather(child, texts, depth + 1);
        }
    }

    /**
     * mapping: GET /v1/files/:key/comments -> {comments: [{id, parent_id, user: {handle}, message, created_at,
     * resolved_at, client_meta: {node_id}}]}.
     */
    @Override
    public List<Comment> comments(String token, String fileKey) throws IOException {
        JsonObject reply = object(call(token, "/v1/files/" + encode(fileKey) + "/comments", false));
        List<Comment> comments = new ArrayList<>();
        for (JsonObject c : objects(reply, "comments")) {
            String parent = text(c, "parent_id");
            JsonObject meta = object(c.get("client_meta"));
            comments.add(new Comment(text(c, "id"), parent == null || parent.isBlank() ? null : parent,
                    text(object(c.get("user")), "handle"), text(c, "message"), instant(c, "created_at"),
                    instant(c, "resolved_at"), text(meta, "node_id")));
        }
        return comments;
    }

    /** mapping: GET /v1/files/:key/versions -> {versions: [{created_at, user: {handle}}]}, newest first. */
    @Override
    public String lastEditor(String token, String fileKey) throws IOException {
        JsonElement reply = call(token, "/v1/files/" + encode(fileKey) + "/versions", true);
        if (reply == null) {
            return null;
        }
        List<JsonObject> versions = objects(object(reply), "versions");
        return versions.isEmpty() ? null : text(object(versions.get(0).get("user")), "handle");
    }

    // ---- HTTP plumbing ---------------------------------------------------------------------

    /**
     * One GET with retries; returns the parsed JSON body. With {@code optional}, a 404 or a 403 that is not
     * about the token gives null instead of an error.
     */
    private JsonElement call(String token, String pathAndQuery, boolean optional) throws IOException {
        for (int attempt = 0; ; attempt++) {
            HttpResponse<String> response = send(token, pathAndQuery);
            int status = response.statusCode();
            if (status == 401) {
                throw new SourceAccessException(REJECTED);
            }
            if (status == 403) {
                String reason = errorText(response.body());
                if (reason.contains("token")) {
                    throw new SourceAccessException(REJECTED);
                }
                if (optional) {
                    return null;
                }
                if (reason.contains("scope")) {
                    throw new SourceAccessException(MISSING_SCOPE);
                }
                throw new IOException("Figma refused access (HTTP 403)");
            }
            if (status == 404) {
                if (optional) {
                    return null;
                }
                throw new IOException("Figma could not find it (HTTP 404)");
            }
            if (status == 429 || status == 500 || status == 502 || status == 503 || status == 504) {
                Long asked = retryAfter(response);
                if (status == 429 && asked != null && asked > MAX_WAIT_SECONDS) {
                    throw new RateLimited("Figma is limiting how fast tools0 can read and asks it to wait "
                            + describeWait(asked) + ". The sync tries again later.");
                }
                if (attempt >= MAX_RETRIES) {
                    if (status == 429) {
                        throw new RateLimited("Figma is limiting how fast tools0 can read. The sync tries again later.");
                    }
                    throw new IOException("Figma answered HTTP " + status);
                }
                long wait = asked != null ? Math.max(0, asked) : Math.min(MAX_WAIT_SECONDS, DEFAULT_WAIT_SECONDS << attempt);
                log.info("Figma answered {}, waiting {}s (retry {} of {})", status, wait, attempt + 1, MAX_RETRIES);
                sleeper.accept(wait);
                continue;
            }
            if (status / 100 != 2) {
                throw new IOException("Figma answered HTTP " + status);
            }
            try {
                JsonElement parsed = GSON.fromJson(response.body(), JsonElement.class);
                if (parsed == null || parsed instanceof JsonNull || !parsed.isJsonObject()) {
                    throw new IOException("Figma sent a reply tools0 could not read");
                }
                return parsed;
            } catch (JsonParseException e) {
                throw new IOException("Figma sent a reply tools0 could not read");
            }
        }
    }

    private HttpResponse<String> send(String token, String pathAndQuery) throws IOException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + pathAndQuery))
                .timeout(Duration.ofSeconds(90))
                .header("X-Figma-Token", token)
                .header("Accept", "application/json")
                .GET()
                .build();
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Figma call interrupted");
        } catch (IOException e) {
            // Class name only: nothing from the request belongs in a message.
            throw new IOException("Could not reach Figma (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** The error text of a refusal, lowercase: Figma sends {@code {"status": 403, "err": "Invalid token"}}. */
    private static String errorText(String body) {
        try {
            JsonObject o = GSON.fromJson(body, JsonObject.class);
            String err = o == null ? null : text(o, "err");
            if (err == null && o != null) {
                err = text(o, "message");
            }
            return err == null ? "" : err.toLowerCase(Locale.ROOT);
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static Long retryAfter(HttpResponse<String> response) {
        String header = response.headers().firstValue("Retry-After").orElse(null);
        if (header == null) {
            return null;
        }
        try {
            return Long.parseLong(header.strip());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String describeWait(long seconds) {
        if (seconds < 120) {
            return seconds + " seconds";
        }
        long minutes = (seconds + 59) / 60;
        return minutes < 120 ? minutes + " minutes" : (minutes + 59) / 60 + " hours";
    }

    private static void sleepSeconds(long seconds) {
        try {
            Thread.sleep(seconds * 1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    // ---- JSON helpers ----------------------------------------------------------------------

    private static JsonObject object(JsonElement e) {
        return e instanceof JsonObject o ? o : null;
    }

    private static List<JsonObject> objects(JsonObject parent, String name) {
        List<JsonObject> list = new ArrayList<>();
        if (parent != null && parent.get(name) instanceof JsonArray array) {
            for (JsonElement e : array) {
                if (e.isJsonObject()) {
                    list.add(e.getAsJsonObject());
                }
            }
        }
        return list;
    }

    /** A string field; numbers are returned as text. Null when missing or JSON null. */
    private static String text(JsonObject parent, String name) {
        if (parent == null) {
            return null;
        }
        JsonElement e = parent.get(name);
        if (e == null || e instanceof JsonNull || !e.isJsonPrimitive()) {
            return null;
        }
        return e.getAsString();
    }

    private static Instant instant(JsonObject parent, String name) {
        String value = text(parent, name);
        if (value == null) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (RuntimeException e) {
            try {
                return Instant.parse(value);
            } catch (RuntimeException e2) {
                return null;
            }
        }
    }
}
