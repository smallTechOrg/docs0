package com.tools0.source.figma;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * The network edge to Figma's REST API. Every call takes the personal access token explicitly, so a
 * token can be tested before it is stored. Throws {@link com.tools0.source.SourceAccessException} when
 * Figma rejects the token. Read-only: tools0 never changes anything in Figma.
 */
public interface FigmaClient {

    /** The person whose token it is. */
    record Me(String handle, String email) {}

    /** A project of a team. */
    record Project(String id, String name) {}

    /** A team's name and its projects (the token's owner must be able to see the team). */
    record TeamProjects(String teamId, String teamName, List<Project> projects) {}

    /** A file as a project lists it. */
    record FileSummary(String key, String name, Instant lastModified) {}

    /**
     * A top-level node of a page (a frame, section, component or group). {@code texts} holds the text
     * directly on the page for a top-level text node, and is empty from {@link #file}.
     */
    record Frame(String id, String name, String type, List<String> texts) {}

    /** One page (canvas) of a file with its top-level nodes. */
    record Page(String id, String name, List<Frame> frames) {}

    /** A file read shallowly: pages and their top-level nodes, no deeper. */
    record FileTree(String key, String name, Instant lastModified, String version, String editorType,
                    List<Page> pages) {}

    /** A comment or a reply ({@code parentId} set). {@code nodeId} is the node it is pinned to, if any. */
    record Comment(String id, String parentId, String author, String message, Instant createdAt,
                   Instant resolvedAt, String nodeId) {}

    /**
     * Figma kept limiting the rate after the bounded waits, or asked for a wait longer than tools0 will
     * sit through. The message is written for an admin.
     */
    class RateLimited extends IOException {
        public RateLimited(String message) {
            super(message);
        }
    }

    Me me(String token) throws IOException;

    /** The team's name and projects. A team the token cannot see fails with an IOException. */
    TeamProjects projects(String token, String teamId) throws IOException;

    /** Every file of a project. */
    List<FileSummary> files(String token, String projectId) throws IOException;

    /** The file's pages and their top-level nodes (two levels deep). */
    FileTree file(String token, String fileKey) throws IOException;

    /**
     * The text under each of the given nodes, in document order, keyed by node id. Nodes Figma does not
     * return are absent.
     */
    Map<String, List<String>> texts(String token, String fileKey, List<String> nodeIds) throws IOException;

    /** Every comment and reply on the file. */
    List<Comment> comments(String token, String fileKey) throws IOException;

    /** Who made the latest version of the file, or null when Figma does not say (or the token may not ask). */
    String lastEditor(String token, String fileKey) throws IOException;
}
