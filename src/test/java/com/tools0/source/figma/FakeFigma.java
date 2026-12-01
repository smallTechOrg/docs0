package com.tools0.source.figma;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A local stand-in for Figma's REST API with teams, projects, files (as node trees) and comments held in
 * memory. It answers the calls {@link HttpFigmaClient} makes, in the documented shapes, checks the
 * {@code X-Figma-Token} header, and can be scripted to refuse, rate-limit or fail. It proves what tools0 sends
 * and how it handles replies; it cannot prove that Figma's real API matches these shapes.
 */
public final class FakeFigma implements AutoCloseable {

    public static final String GOOD_TOKEN = "figd_GOOD_SECRET_TOKEN_123";

    /** A node of a file. Pages are CANVAS nodes; text is {@code characters}. */
    public record Node(String id, String name, String type, String characters, List<Node> children) {

        public static Node page(String id, String name, Node... children) {
            return new Node(id, name, "CANVAS", null, List.of(children));
        }

        public static Node frame(String id, String name, Node... children) {
            return new Node(id, name, "FRAME", null, List.of(children));
        }

        public static Node group(String id, String name, Node... children) {
            return new Node(id, name, "GROUP", null, List.of(children));
        }

        public static Node text(String id, String characters) {
            return new Node(id, characters.length() > 20 ? characters.substring(0, 20) : characters, "TEXT",
                    characters, List.of());
        }
    }

    public record Comment(String id, String parentId, String author, String message, String createdAt,
                          String resolvedAt, String nodeId) {}

    /** A file: what the project list says, and what the file and versions endpoints return. */
    public static final class File {
        public String name;
        public String lastModified;
        public String version = "1";
        public String editorType = "figma";
        public String editor = "Asha Rao";
        public List<Node> pages = new ArrayList<>();
        public List<Comment> comments = new ArrayList<>();
    }

    public record Resp(int status, String body, Map<String, String> headers) {
        public static Resp of(int status, String body) {
            return new Resp(status, body, Map.of());
        }
    }

    public final Map<String, String> teamNames = Collections.synchronizedMap(new LinkedHashMap<>());
    public final Map<String, List<String>> teamProjects = Collections.synchronizedMap(new LinkedHashMap<>());
    public final Map<String, String> projectNames = Collections.synchronizedMap(new LinkedHashMap<>());
    public final Map<String, List<String>> projectFiles = Collections.synchronizedMap(new LinkedHashMap<>());
    public final Map<String, File> files = Collections.synchronizedMap(new LinkedHashMap<>());
    /** Replies served before anything else, one per request, whatever the path. */
    public final Deque<Resp> next = new ConcurrentLinkedDeque<>();
    /** A path (without query) that always gets this reply. */
    public final Map<String, Resp> broken = Collections.synchronizedMap(new LinkedHashMap<>());
    /** Every request as {@code path?query} (query decoded). */
    public final List<String> requests = new CopyOnWriteArrayList<>();
    public final List<String> tokensSeen = new CopyOnWriteArrayList<>();
    public final List<Long> sleeps = new CopyOnWriteArrayList<>();
    public volatile String acceptedToken = GOOD_TOKEN;
    /** How a wrong token is refused: Figma answers 403 "Invalid token"; 401 is handled the same way. */
    public volatile int rejectStatus = 403;

    private final HttpServer server;

    public FakeFigma() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** The real client pointed at this server; waits are recorded in {@link #sleeps}, not slept. */
    public HttpFigmaClient client() {
        return new HttpFigmaClient(url(), sleeps::add);
    }

    public void reset() {
        teamNames.clear();
        teamProjects.clear();
        projectNames.clear();
        projectFiles.clear();
        files.clear();
        next.clear();
        broken.clear();
        requests.clear();
        tokensSeen.clear();
        sleeps.clear();
        acceptedToken = GOOD_TOKEN;
        rejectStatus = 403;
    }

    // ---- building the content ---------------------------------------------------------------

    public void team(String id, String name, String... projectIds) {
        teamNames.put(id, name);
        teamProjects.put(id, new ArrayList<>(Arrays.asList(projectIds)));
    }

    public void project(String id, String name, String... fileKeys) {
        projectNames.put(id, name);
        projectFiles.put(id, new ArrayList<>(Arrays.asList(fileKeys)));
    }

    public File file(String key, String name, String lastModified, Node... pages) {
        File f = new File();
        f.name = name;
        f.lastModified = lastModified;
        f.pages = new ArrayList<>(List.of(pages));
        files.put(key, f);
        return f;
    }

    /** How many requests went to paths starting with this. */
    public long count(String pathPrefix) {
        return requests.stream().filter(r -> r.startsWith(pathPrefix)).count();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    // ---- serving ----------------------------------------------------------------------------

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String query = exchange.getRequestURI().getQuery();
        requests.add(query == null ? path : path + "?" + query);
        String token = exchange.getRequestHeaders().getFirst("X-Figma-Token");
        tokensSeen.add(token == null ? "" : token);
        Resp resp = next.poll();
        if (resp == null) {
            resp = broken.get(path);
        }
        if (resp == null) {
            resp = token == null || !token.equals(acceptedToken)
                    ? Resp.of(rejectStatus, "{\"status\":" + rejectStatus + ",\"err\":\"Invalid token\"}")
                    : route(path, query);
        }
        byte[] bytes = resp.body().getBytes(StandardCharsets.UTF_8);
        resp.headers().forEach((k, v) -> exchange.getResponseHeaders().add(k, v));
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(resp.status(), bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static final Resp NOT_FOUND = Resp.of(404, "{\"status\":404,\"err\":\"Not found\"}");

    private Resp route(String path, String query) {
        String[] parts = path.split("/");
        // ["", "v1", ...]
        if (path.equals("/v1/me")) {
            JsonObject me = new JsonObject();
            me.addProperty("id", "u1");
            me.addProperty("email", "asha@example.com");
            me.addProperty("handle", "Asha Rao");
            return ok(me);
        }
        if (parts.length == 5 && parts[2].equals("teams") && parts[4].equals("projects")) {
            String team = parts[3];
            if (!teamNames.containsKey(team)) {
                return NOT_FOUND;
            }
            JsonObject reply = new JsonObject();
            reply.addProperty("name", teamNames.get(team));
            JsonArray projects = new JsonArray();
            for (String id : teamProjects.getOrDefault(team, List.of())) {
                JsonObject p = new JsonObject();
                p.addProperty("id", id);
                p.addProperty("name", projectNames.getOrDefault(id, id));
                projects.add(p);
            }
            reply.add("projects", projects);
            return ok(reply);
        }
        if (parts.length == 5 && parts[2].equals("projects") && parts[4].equals("files")) {
            String project = parts[3];
            if (!projectNames.containsKey(project)) {
                return NOT_FOUND;
            }
            JsonObject reply = new JsonObject();
            reply.addProperty("name", projectNames.get(project));
            JsonArray list = new JsonArray();
            for (String key : projectFiles.getOrDefault(project, List.of())) {
                File f = files.get(key);
                if (f == null) {
                    continue;
                }
                JsonObject o = new JsonObject();
                o.addProperty("key", key);
                o.addProperty("name", f.name);
                o.addProperty("thumbnail_url", "https://example.com/thumb.png");
                o.addProperty("last_modified", f.lastModified);
                list.add(o);
            }
            reply.add("files", list);
            return ok(reply);
        }
        if (parts.length >= 4 && parts[2].equals("files")) {
            File f = files.get(parts[3]);
            if (f == null) {
                return NOT_FOUND;
            }
            if (parts.length == 4) {
                return ok(fileJson(f, query));
            }
            if (parts.length == 5 && parts[4].equals("comments")) {
                return ok(commentsJson(f));
            }
            if (parts.length == 5 && parts[4].equals("versions")) {
                JsonObject reply = new JsonObject();
                JsonArray versions = new JsonArray();
                JsonObject v = new JsonObject();
                v.addProperty("id", f.version);
                v.addProperty("created_at", f.lastModified);
                JsonObject user = new JsonObject();
                user.addProperty("id", "u1");
                user.addProperty("handle", f.editor);
                v.add("user", user);
                versions.add(v);
                reply.add("versions", versions);
                return ok(reply);
            }
        }
        return NOT_FOUND;
    }

    private JsonObject fileJson(File f, String query) {
        Map<String, String> params = new LinkedHashMap<>();
        if (query != null) {
            for (String pair : query.split("&")) {
                int eq = pair.indexOf('=');
                params.put(eq < 0 ? pair : pair.substring(0, eq), eq < 0 ? "" : pair.substring(eq + 1));
            }
        }
        JsonObject reply = new JsonObject();
        reply.addProperty("name", f.name);
        reply.addProperty("lastModified", f.lastModified);
        reply.addProperty("version", f.version);
        reply.addProperty("editorType", f.editorType);
        reply.addProperty("role", "viewer");
        JsonObject document = new JsonObject();
        document.addProperty("id", "0:0");
        document.addProperty("name", "Document");
        document.addProperty("type", "DOCUMENT");
        JsonArray pages = new JsonArray();
        if (params.containsKey("ids")) {
            Set<String> ids = new HashSet<>(Arrays.asList(params.get("ids").split(",")));
            for (Node page : f.pages) {
                JsonArray kept = new JsonArray();
                for (Node child : page.children()) {
                    if (ids.contains(child.id())) {
                        kept.add(node(child, Integer.MAX_VALUE));
                    }
                }
                if (!kept.isEmpty()) {
                    JsonObject p = node(page, 0);
                    p.add("children", kept);
                    pages.add(p);
                }
            }
        } else {
            int depth = params.containsKey("depth") ? Integer.parseInt(params.get("depth")) : Integer.MAX_VALUE;
            for (Node page : f.pages) {
                pages.add(node(page, depth - 1));
            }
        }
        document.add("children", pages);
        reply.add("document", document);
        return reply;
    }

    /** A node with {@code levels} more levels of children below it. */
    private static JsonObject node(Node n, int levels) {
        JsonObject o = new JsonObject();
        o.addProperty("id", n.id());
        o.addProperty("name", n.name());
        o.addProperty("type", n.type());
        if (n.characters() != null) {
            o.addProperty("characters", n.characters());
        }
        if (levels > 0 && !n.children().isEmpty()) {
            JsonArray children = new JsonArray();
            for (Node c : n.children()) {
                children.add(node(c, levels == Integer.MAX_VALUE ? levels : levels - 1));
            }
            o.add("children", children);
        }
        return o;
    }

    private static JsonObject commentsJson(File f) {
        JsonArray list = new JsonArray();
        for (Comment c : f.comments) {
            JsonObject o = new JsonObject();
            o.addProperty("id", c.id());
            o.addProperty("file_key", "k");
            o.addProperty("parent_id", c.parentId() == null ? "" : c.parentId());
            JsonObject user = new JsonObject();
            user.addProperty("handle", c.author());
            user.addProperty("img_url", "https://example.com/a.png");
            o.add("user", user);
            o.addProperty("created_at", c.createdAt());
            if (c.resolvedAt() != null) {
                o.addProperty("resolved_at", c.resolvedAt());
            } else {
                o.add("resolved_at", com.google.gson.JsonNull.INSTANCE);
            }
            o.addProperty("message", c.message());
            JsonObject meta = new JsonObject();
            if (c.nodeId() != null) {
                meta.addProperty("node_id", c.nodeId());
            }
            o.add("client_meta", meta);
            o.addProperty("order_id", "1");
            list.add(o);
        }
        JsonObject reply = new JsonObject();
        reply.add("comments", list);
        return reply;
    }

    private static Resp ok(JsonObject body) {
        return Resp.of(200, body.toString());
    }

    /** A time {@code seconds} after a fixed start, as Figma writes it. */
    public static String at(long seconds) {
        return Instant.parse("2026-11-01T10:00:00Z").plusSeconds(seconds).toString();
    }
}
