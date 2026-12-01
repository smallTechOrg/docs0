package com.tools0.source.figma;

import com.tools0.knowledge.DocumentStore.DocumentWrite;
import com.tools0.source.figma.FigmaClient.Comment;
import com.tools0.source.figma.FigmaClient.FileTree;
import com.tools0.source.figma.FigmaClient.Frame;
import com.tools0.source.figma.FigmaClient.Page;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Turns a Figma file, and separately its comments, into plain text documents with labelled fields. Pure. */
final class FigmaRender {

    static final String FILE_MIME = "application/vnd.figma.file";
    static final String COMMENTS_MIME = "application/vnd.figma.comments";
    static final String WEB = "https://www.figma.com";

    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'")
            .withZone(ZoneOffset.UTC);

    /** A rendered document and whether its text was cut at the cap. */
    record Rendered(DocumentWrite doc, boolean truncated) {}

    /** Where a file was found. */
    record Place(String projectName, String teamName) {}

    private FigmaRender() {}

    static String fileId(String key) {
        return "file:" + key;
    }

    static String commentsId(String key) {
        return "comments:" + key;
    }

    /**
     * The link to a file, or to one node of it ({@code nodeId} like {@code 1:2}, written {@code 1-2} in links).
     * FigJam files open under /board/, Slides under /slides/, everything else under /design/.
     */
    static String link(String editorType, String key, String name, String nodeId) {
        String kind = "figjam".equalsIgnoreCase(editorType) ? "board"
                : "slides".equalsIgnoreCase(editorType) ? "slides" : "design";
        String url = WEB + "/" + kind + "/" + key + "/" + slug(name);
        return nodeId == null || nodeId.isBlank() ? url : url + "?node-id=" + nodeId.replace(':', '-');
    }

    /** A file link with a node appended, built on an existing file link. */
    static String nodeLink(String fileLink, String nodeId) {
        if (nodeId == null || nodeId.isBlank()) {
            return fileLink;
        }
        int q = fileLink.indexOf('?');
        String base = q < 0 ? fileLink : fileLink.substring(0, q);
        return base + "?node-id=" + nodeId.replace(':', '-');
    }

    static String slug(String name) {
        String s = name == null ? "" : name.replaceAll("[^A-Za-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (s.length() > 60) {
            s = s.substring(0, 60).replaceAll("-+$", "");
        }
        return s.isEmpty() ? "Untitled" : s;
    }

    /**
     * The file document: labelled File, Project, Team, Last modified (and by whom) and Link, then every page and
     * its top-level frames, each with its link and its text. Text stops at {@code maxChars}; a cut, or frames
     * that were never read ({@code framesCut}), is said in the text.
     */
    static Rendered file(FileTree tree, Instant listedModified, Place place, String lastEditor,
                         Map<String, List<String>> texts, int maxChars, boolean framesCut) {
        String name = blank(tree.name()) ? "Untitled" : tree.name().strip();
        String fileLink = link(tree.editorType(), tree.key(), name, null);
        Instant modified = listedModified != null ? listedModified : tree.lastModified();

        StringBuilder head = new StringBuilder();
        field(head, "File", name);
        field(head, "Type", "figjam".equalsIgnoreCase(tree.editorType()) ? "FigJam board"
                : "slides".equalsIgnoreCase(tree.editorType()) ? "Figma Slides" : "Figma design file");
        field(head, "Project", place == null ? null : place.projectName());
        field(head, "Team", place == null ? null : place.teamName());
        String when = modified == null ? null : DATE_TIME.format(modified);
        field(head, "Last modified", when == null ? null : blank(lastEditor) ? when : when + " by " + lastEditor.strip());
        field(head, "Link", fileLink);
        List<String> pageNames = tree.pages().stream().map(p -> blank(p.name()) ? "Untitled page" : p.name().strip()).toList();
        field(head, "Pages", pageNames.isEmpty() ? null : String.join(", ", pageNames));

        StringBuilder body = new StringBuilder();
        boolean truncated = framesCut;
        outer:
        for (Page page : tree.pages()) {
            String pageName = blank(page.name()) ? "Untitled page" : page.name().strip();
            if (!append(body, "\nPage: " + pageName + "\nLink: " + nodeLink(fileLink, page.id()) + "\n", maxChars)) {
                truncated = true;
                break;
            }
            for (Frame frame : page.frames()) {
                List<String> lines = new ArrayList<>(frame.texts());
                List<String> under = texts.get(frame.id());
                if (under != null) {
                    lines.addAll(under);
                }
                boolean isText = "TEXT".equals(frame.type());
                String label = label(frame.type());
                String frameName = blank(frame.name()) ? "Untitled" : frame.name().strip();
                StringBuilder part = new StringBuilder();
                part.append('\n').append(label).append(": ").append(frameName).append('\n');
                part.append("Link: ").append(nodeLink(fileLink, frame.id())).append('\n');
                if (!append(body, part.toString(), maxChars)) {
                    truncated = true;
                    break outer;
                }
                for (String line : lines) {
                    String text = line.strip();
                    if (text.isEmpty() || (isText && text.equals(frameName))) {
                        continue;
                    }
                    if (!append(body, text + "\n", maxChars)) {
                        truncated = true;
                        break outer;
                    }
                }
            }
        }
        if (truncated) {
            body.append(String.format("%n[Truncated: this file has more text than tools0 indexes (%,d characters). "
                    + "Open it in Figma for the rest.]%n", maxChars));
        }
        DocumentWrite doc = new DocumentWrite(fileId(tree.key()), name, FILE_MIME, fileLink,
                blank(lastEditor) ? null : lastEditor.strip(), null, modified, head + body.toString());
        return new Rendered(doc, truncated);
    }

    /**
     * The comments document of a file, or null when it has none: each thread oldest first, a top-level comment
     * with its author, date, open or resolved, and the frame it is pinned to; replies indented under it.
     */
    static Rendered comments(String key, String fileName, String fileLink, Place place, List<Comment> comments,
                             int maxChars) {
        List<Comment> live = comments.stream().filter(c -> c != null && !blank(c.message())).toList();
        if (live.isEmpty()) {
            return null;
        }
        String name = blank(fileName) ? "Untitled" : fileName.strip();
        Comparator<Comment> byTime = Comparator.comparing(Comment::createdAt, Comparator.nullsFirst(Comparator.naturalOrder()));
        Map<String, List<Comment>> replies = new LinkedHashMap<>();
        List<Comment> roots = new ArrayList<>();
        java.util.Set<String> ids = new java.util.HashSet<>();
        live.forEach(c -> ids.add(c.id()));
        for (Comment c : live) {
            if (c.parentId() != null && ids.contains(c.parentId())) {
                replies.computeIfAbsent(c.parentId(), k -> new ArrayList<>()).add(c);
            } else {
                roots.add(c);
            }
        }
        roots.sort(byTime);

        StringBuilder head = new StringBuilder();
        field(head, "File", name);
        field(head, "Project", place == null ? null : place.projectName());
        field(head, "Team", place == null ? null : place.teamName());
        long open = roots.stream().filter(c -> c.resolvedAt() == null).count();
        field(head, "Comments", roots.size() + " threads, " + open + " open, " + (roots.size() - open) + " resolved");
        field(head, "Link", fileLink);

        StringBuilder body = new StringBuilder();
        boolean truncated = false;
        Instant latest = null;
        for (Comment root : roots) {
            StringBuilder part = new StringBuilder("\n");
            part.append(line(root)).append(root.resolvedAt() == null ? " (open)" : " (resolved "
                    + DATE_TIME.format(root.resolvedAt()) + ")").append(": ").append(root.message().strip()).append('\n');
            if (!blank(root.nodeId())) {
                part.append("Pinned to: ").append(nodeLink(fileLink, root.nodeId())).append('\n');
            }
            List<Comment> thread = replies.getOrDefault(root.id(), List.of()).stream().sorted(byTime).toList();
            for (Comment reply : thread) {
                part.append("  Reply ").append(line(reply)).append(": ").append(reply.message().strip()).append('\n');
                latest = later(latest, reply.createdAt());
            }
            latest = later(later(latest, root.createdAt()), root.resolvedAt());
            if (!append(body, part.toString(), maxChars)) {
                truncated = true;
                break;
            }
        }
        if (truncated) {
            body.append(String.format("%n[Truncated: this file has more comments than tools0 indexes (%,d characters). "
                    + "Open it in Figma for the rest.]%n", maxChars));
        }
        DocumentWrite doc = new DocumentWrite(commentsId(key), "Comments: " + name, COMMENTS_MIME, fileLink,
                null, null, latest, head + body.toString());
        return new Rendered(doc, truncated);
    }

    private static String line(Comment c) {
        String who = blank(c.author()) ? "Someone" : c.author().strip();
        return c.createdAt() == null ? who : "[" + DATE_TIME.format(c.createdAt()) + "] " + who;
    }

    private static Instant later(Instant a, Instant b) {
        if (a == null) {
            return b;
        }
        return b == null || !b.isAfter(a) ? a : b;
    }

    private static String label(String type) {
        if (type == null) {
            return "Frame";
        }
        return switch (type) {
            case "TEXT" -> "Text";
            case "SECTION" -> "Section";
            case "COMPONENT" -> "Component";
            case "COMPONENT_SET" -> "Component set";
            case "INSTANCE" -> "Instance";
            case "GROUP" -> "Group";
            case "STICKY" -> "Sticky";
            case "SHAPE_WITH_TEXT" -> "Shape";
            default -> "Frame";
        };
    }

    /** Appends when the result stays within {@code max}; false (and nothing appended) otherwise. */
    private static boolean append(StringBuilder body, String text, int max) {
        if (body.length() + text.length() > max) {
            return false;
        }
        body.append(text);
        return true;
    }

    private static void field(StringBuilder body, String label, String value) {
        if (!blank(value)) {
            body.append(label).append(": ").append(value).append('\n');
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
