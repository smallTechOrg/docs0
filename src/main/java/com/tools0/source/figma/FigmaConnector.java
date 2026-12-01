package com.tools0.source.figma;

import com.tools0.knowledge.DocumentStore;
import com.tools0.knowledge.DocumentStore.DocumentWrite;
import com.tools0.knowledge.DocumentStore.Stored;
import com.tools0.source.Source;
import com.tools0.source.SourceAccessException;
import com.tools0.source.SourceConnector;
import com.tools0.source.SourceCredential;
import com.tools0.source.StatusText;
import com.tools0.source.SyncCounts;
import com.tools0.source.SyncRun;
import com.tools0.source.SyncRunRepository;
import com.tools0.source.figma.FigmaClient.FileSummary;
import com.tools0.source.figma.FigmaClient.FileTree;
import com.tools0.source.figma.FigmaClient.Frame;
import com.tools0.source.figma.FigmaClient.Page;
import com.tools0.source.figma.FigmaClient.Project;
import com.tools0.source.figma.FigmaClient.RateLimited;
import com.tools0.source.figma.FigmaClient.TeamProjects;
import com.tools0.source.figma.FigmaRender.Place;
import com.tools0.source.figma.FigmaRender.Rendered;
import com.tools0.web.StatusContributor;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Keeps the files of the Figma projects an admin chose in step with Figma. Per file two documents: the file
 * ({@code file:<key>}: pages, top-level frames and their text) and its comments ({@code comments:<key>}, only
 * when it has any). A file whose {@code last_modified} is unchanged is not read again; its comments are read
 * again once per UTC day (comments do not change a file's modified time). The day of the last comment check is
 * kept in the file document's version as {@code <figma version>;comments=<yyyy-mm-dd>}.
 */
@Component
public class FigmaConnector implements SourceConnector, StatusContributor {

    public static final String KIND = FigmaConnection.KIND;
    public static final String NAME = FigmaConnection.NAME;

    /** Text nodes are read for at most this many top-level frames per file; the rest is recorded as truncated. */
    static final int MAX_FRAMES = 1000;
    private static final int FRAMES_PER_CALL = HttpFigmaClient.IDS_PER_CALL;
    private static final String COMMENTS_MARK = ";comments=";

    private static final Logger log = LoggerFactory.getLogger(FigmaConnector.class);

    private final FigmaClient client;
    private final FigmaConnection connection;
    private final DocumentStore documents;
    private final SyncRunRepository runs;
    private final int maxChars;
    private final Clock clock;

    @Autowired
    public FigmaConnector(FigmaClient client, FigmaConnection connection, DocumentStore documents,
                          SyncRunRepository runs, @Value("${tools0.figma.max-chars:100000}") int maxChars) {
        this(client, connection, documents, runs, maxChars, Clock.systemUTC());
    }

    FigmaConnector(FigmaClient client, FigmaConnection connection, DocumentStore documents, SyncRunRepository runs,
                   int maxChars, Clock clock) {
        this.client = client;
        this.connection = connection;
        this.documents = documents;
        this.runs = runs;
        this.maxChars = Math.max(1000, maxChars);
        this.clock = clock;
    }

    @Override
    public String kind() {
        return KIND;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String visibility() {
        return FigmaConnection.VISIBILITY;
    }

    /** Most characters of text indexed per file (and per file's comments). */
    public int maxChars() {
        return maxChars;
    }

    /** True when Figma is connected and something is chosen, or documents remain from an earlier choice. */
    @Override
    public boolean configured(long tenantId) {
        Optional<Source> source = connection.source(tenantId);
        if (source.isEmpty() || connection.credential(tenantId).isEmpty()) {
            return false;
        }
        return !connection.selection(tenantId).isEmpty() || documents.count(tenantId, source.get().id()) > 0;
    }

    /** One file found in a chosen project. */
    private record Listed(FileSummary file, Place place) {}

    @Override
    public SyncCounts sync(long tenantId, long sourceId) throws IOException {
        FigmaSelection selection = connection.selection(tenantId);
        String token = selection.isEmpty() ? null : connection.token(tenantId);
        // Every chosen project is listed before anything is written or deleted: a rejected token or a team
        // that cannot be read leaves the stored documents as they were.
        Map<String, Listed> listed = selection.isEmpty() ? Map.of() : list(token, selection);

        Map<String, Stored> stored = documents.stored(tenantId, sourceId);
        Map<String, String> versions = documents.versions(tenantId, sourceId);
        String today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC).toString();
        Set<String> keep = new HashSet<>();
        int added = 0;
        int updated = 0;
        int failed = 0;
        int due = 0;
        int done = 0;
        RateLimited limited = null;

        for (Listed item : listed.values()) {
            FileSummary f = item.file();
            String fileId = FigmaRender.fileId(f.key());
            String commentsId = FigmaRender.commentsId(f.key());
            keep.add(fileId);
            if (stored.containsKey(commentsId)) {
                keep.add(commentsId);
            }
            Stored before = stored.get(fileId);
            String version = versions.get(fileId);
            boolean fileChanged = before == null || f.lastModified() == null
                    || !Objects.equals(before.modifiedAt(), f.lastModified());
            boolean commentsDue = fileChanged || !today.equals(commentsChecked(version));
            if (!fileChanged && !commentsDue) {
                continue;
            }
            due++;
            if (limited != null) {
                continue;
            }
            String fileLink = before != null && before.url() != null ? before.url()
                    : FigmaRender.link(null, f.key(), f.name(), null);
            String fileName = f.name();
            String figmaVersion = figmaVersion(version);
            try {
                if (fileChanged) {
                    FileTree tree = client.file(token, f.key());
                    Rendered rendered = renderFile(token, tree, f, item.place());
                    DocumentWrite doc = rendered.doc();
                    if (rendered.truncated()) {
                        log.info("Figma file {} has more text than is indexed; stored truncated", f.key());
                    }
                    documents.upsert(tenantId, sourceId, doc, version(tree.version(), commentsChecked(version)));
                    if (before == null) {
                        added++;
                    } else {
                        updated++;
                    }
                    fileLink = doc.url();
                    fileName = doc.title();
                    figmaVersion = tree.version();
                }
                Rendered comments = FigmaRender.comments(f.key(), fileName, fileLink, item.place(),
                        client.comments(token, f.key()), maxChars);
                if (comments == null) {
                    keep.remove(commentsId);
                } else {
                    keep.add(commentsId);
                    Stored old = stored.get(commentsId);
                    DocumentWrite doc = comments.doc();
                    if (old == null || !Objects.equals(old.modifiedAt(), doc.modifiedAt())
                            || !Objects.equals(old.url(), doc.url())
                            || !Objects.equals(old.contentHash(), DocumentStore.contentHash(doc.body()))) {
                        documents.upsert(tenantId, sourceId, doc);
                        if (old == null) {
                            added++;
                        } else {
                            updated++;
                        }
                    }
                }
                documents.setVersion(tenantId, sourceId, fileId, version(figmaVersion, today));
                done++;
            } catch (SourceAccessException e) {
                throw e;
            } catch (RateLimited e) {
                // Stop asking: every further call would be refused too. What is stored stays.
                limited = e;
            } catch (IOException | RuntimeException e) {
                // The stored copies (if any) stay; the next sync tries again.
                failed++;
                log.warn("Figma file {} could not be read: {}", f.key(), e.getClass().getName());
            }
        }

        Set<String> gone = new HashSet<>(stored.keySet());
        gone.removeAll(keep);
        int removed = documents.markDeleted(tenantId, sourceId, gone);
        if (limited != null) {
            throw new IOException(limited.getMessage() + " " + done + " of " + due
                    + " changed files were read; the rest are read at a later sync.");
        }
        return new SyncCounts(added, updated, removed, 0, failed);
    }

    /** Lists the files of every chosen project, by file key, in the order the admin's teams were entered. */
    private Map<String, Listed> list(String token, FigmaSelection selection) throws IOException {
        Map<String, Listed> listed = new LinkedHashMap<>();
        for (FigmaSelection.Team team : selection.teams()) {
            Set<String> chosen = new HashSet<>();
            for (FigmaSelection.Project p : selection.projects()) {
                if (team.id().equals(p.teamId())) {
                    chosen.add(p.id());
                }
            }
            if (!team.allProjects() && chosen.isEmpty()) {
                continue;
            }
            String teamLabel = team.name() == null || team.name().isBlank() ? team.id() : team.name();
            TeamProjects projects;
            try {
                projects = client.projects(token, team.id());
            } catch (SourceAccessException e) {
                throw e;
            } catch (IOException e) {
                throw new IOException("Could not read the Figma team \"" + teamLabel + "\" (" + e.getMessage()
                        + "). If tools0's token can no longer see it, remove the team on the Sources page.");
            }
            String teamName = projects.teamName() == null || projects.teamName().isBlank() ? teamLabel
                    : projects.teamName();
            for (Project project : projects.projects()) {
                if (!team.allProjects() && !chosen.contains(project.id())) {
                    continue;
                }
                List<FileSummary> files;
                try {
                    files = client.files(token, project.id());
                } catch (SourceAccessException e) {
                    throw e;
                } catch (IOException e) {
                    throw new IOException("Could not read the Figma project \"" + project.name() + "\" ("
                            + e.getMessage() + ").");
                }
                for (FileSummary file : files) {
                    listed.putIfAbsent(file.key(), new Listed(file, new Place(project.name(), teamName)));
                }
            }
        }
        return listed;
    }

    /** Reads the text under the file's top-level frames, a batch at a time, until the cap is reached. */
    private Rendered renderFile(String token, FileTree tree, FileSummary listed, Place place) throws IOException {
        List<String> frameIds = new ArrayList<>();
        for (Page page : tree.pages()) {
            for (Frame frame : page.frames()) {
                if (!"TEXT".equals(frame.type())) {
                    frameIds.add(frame.id());
                }
            }
        }
        Map<String, List<String>> texts = new HashMap<>();
        boolean framesCut = false;
        long chars = 0;
        for (int from = 0; from < frameIds.size(); from += FRAMES_PER_CALL) {
            if (from >= MAX_FRAMES || chars > maxChars) {
                framesCut = true;
                break;
            }
            List<String> batch = frameIds.subList(from, Math.min(frameIds.size(), from + FRAMES_PER_CALL));
            Map<String, List<String>> part = client.texts(token, tree.key(), batch);
            texts.putAll(part);
            for (List<String> lines : part.values()) {
                for (String line : lines) {
                    chars += line.length() + 1;
                }
            }
        }
        String editor = client.lastEditor(token, tree.key());
        return FigmaRender.file(tree, listed.lastModified(), place, editor, texts, maxChars, framesCut);
    }

    private static String version(String figmaVersion, String commentsDay) {
        return (figmaVersion == null ? "" : figmaVersion) + COMMENTS_MARK + (commentsDay == null ? "" : commentsDay);
    }

    /** The UTC day the comments were last read, from a stored version; null when never. */
    static String commentsChecked(String version) {
        if (version == null) {
            return null;
        }
        int at = version.lastIndexOf(COMMENTS_MARK);
        String day = at < 0 ? "" : version.substring(at + COMMENTS_MARK.length());
        return day.isEmpty() ? null : day;
    }

    /** Figma's own version of the file, from a stored version. */
    static String figmaVersion(String version) {
        if (version == null) {
            return null;
        }
        int at = version.lastIndexOf(COMMENTS_MARK);
        String v = at < 0 ? version : version.substring(0, at);
        return v.isEmpty() ? null : v;
    }

    /** Reads only the database; never calls Figma. */
    @Override
    public ComponentStatus status(long tenantId) {
        Optional<SourceCredential> credential = connection.credential(tenantId);
        if (credential.isEmpty()) {
            return ComponentStatus.off(NAME, "not connected — connect it on the Sources page");
        }
        if (connection.selection(tenantId).isEmpty()) {
            return ComponentStatus.off(NAME, "connected, nothing chosen yet");
        }
        long sourceId = credential.get().sourceId();
        Optional<SyncRun> last = runs.latest(tenantId, sourceId);
        if (last.isEmpty()) {
            return ComponentStatus.up(NAME, "connected as " + credential.get().accountName() + ", waiting for first sync");
        }
        SyncRun run = last.get();
        if (SyncRun.FAILED.equals(run.status())) {
            return ComponentStatus.down(NAME, "last sync failed: " + StatusText.shorten(run.error()));
        }
        long count = documents.count(tenantId, sourceId);
        if (SyncRun.RUNNING.equals(run.status())) {
            return ComponentStatus.up(NAME, count + " documents, sync in progress");
        }
        Instant finished = run.finishedAt();
        return ComponentStatus.up(NAME, count + " documents, last sync "
                + (finished == null ? "unknown" : finished.truncatedTo(ChronoUnit.SECONDS)));
    }
}
