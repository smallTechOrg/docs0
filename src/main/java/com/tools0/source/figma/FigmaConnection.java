package com.tools0.source.figma;

import com.tools0.crypto.TokenCipher;
import com.tools0.knowledge.DocumentStore;
import com.tools0.source.Source;
import com.tools0.source.SourceAccessException;
import com.tools0.source.SourceCredential;
import com.tools0.source.SourceCredentialRepository;
import com.tools0.source.SourceRepository;
import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * A tenant's link to Figma: the stored personal access token (encrypted) and the teams and projects chosen
 * for indexing ({@code source.config}: {@code {"teams":[{id,name,allProjects}], "projects":[{id,name,teamId}]}}).
 * Reads and writes only the database; never calls Figma.
 */
@Service
public class FigmaConnection {

    public static final String KIND = "FIGMA";
    public static final String NAME = "Figma";
    /** Chosen Figma files are shared team knowledge, like chosen Drive folders. */
    public static final String VISIBILITY = "SHARED";
    static final String TEAMS = "teams";
    static final String PROJECTS = "projects";
    /** Most teams one tenant can enter. */
    public static final int MAX_TEAMS = 20;

    private static final Logger log = LoggerFactory.getLogger(FigmaConnection.class);
    private static final Gson GSON = new Gson();

    /** What is stored encrypted. */
    private record Secret(String token) {}

    private final TokenCipher cipher;
    private final SourceRepository sources;
    private final SourceCredentialRepository credentials;
    private final DocumentStore documents;

    public FigmaConnection(TokenCipher cipher, SourceRepository sources, SourceCredentialRepository credentials,
                           DocumentStore documents) {
        this.cipher = cipher;
        this.sources = sources;
        this.credentials = credentials;
        this.documents = documents;
    }

    /** False when TOOLS0_ENCRYPTION_KEY is not set: a token cannot be stored safely. */
    public boolean canStoreSecrets() {
        return cipher.available();
    }

    public Optional<Source> source(long tenantId) {
        return sources.find(tenantId, KIND, NAME);
    }

    /** The stored credential (for the account name), if Figma is connected. */
    public Optional<SourceCredential> credential(long tenantId) {
        return source(tenantId).flatMap(s -> credentials.find(tenantId, s.id()));
    }

    /** The decrypted token. Throws when Figma is not connected or the stored token cannot be read. */
    public String token(long tenantId) throws SourceAccessException {
        SourceCredential credential = credential(tenantId)
                .orElseThrow(() -> new SourceAccessException("Figma is not connected. Connect it on the Sources page."));
        try {
            Secret secret = GSON.fromJson(cipher.decrypt(credential.encryptedSecret()), Secret.class);
            if (secret == null || secret.token() == null || secret.token().isBlank()) {
                throw new IllegalArgumentException("empty");
            }
            return secret.token();
        } catch (IllegalArgumentException | IllegalStateException | JsonParseException | NullPointerException e) {
            throw new SourceAccessException("The stored Figma token cannot be read. Reconnect Figma on the Sources page.");
        }
    }

    /** Stores the token encrypted, replacing any earlier one. The team and project selection is kept. */
    @Transactional
    public void connect(long tenantId, String accountName, String token) {
        Source source = sources.findOrCreate(tenantId, KIND, NAME, VISIBILITY);
        credentials.saveSecret(tenantId, source.id(), accountName, cipher.encrypt(GSON.toJson(new Secret(token))));
        log.info("Figma connected for tenant {} (source {})", tenantId, source.id());
    }

    /** Deletes the token and marks the source's documents deleted. The selection is kept. */
    @Transactional
    public void disconnect(long tenantId) {
        Optional<Source> source = source(tenantId);
        if (source.isEmpty()) {
            return;
        }
        credentials.delete(tenantId, source.get().id());
        int removed = documents.markAllDeleted(tenantId, source.get().id());
        log.info("Figma disconnected for tenant {} (source {}), {} documents removed", tenantId, source.get().id(),
                removed);
    }

    /** The entered teams and ticked projects. */
    public FigmaSelection selection(long tenantId) {
        Optional<Source> source = source(tenantId);
        if (source.isEmpty()) {
            return FigmaSelection.NONE;
        }
        long id = source.get().id();
        List<FigmaSelection.Team> teams = GSON.fromJson(sources.configList(tenantId, id, TEAMS),
                new TypeToken<List<FigmaSelection.Team>>() {}.getType());
        List<FigmaSelection.Project> projects = GSON.fromJson(sources.configList(tenantId, id, PROJECTS),
                new TypeToken<List<FigmaSelection.Project>>() {}.getType());
        return new FigmaSelection(teams == null ? List.of() : List.copyOf(teams),
                projects == null ? List.of() : List.copyOf(projects));
    }

    /** Adds a team (or renames one already entered); new teams start with no projects chosen. */
    @Transactional
    public void addTeam(long tenantId, String teamId, String teamName) {
        FigmaSelection current = selection(tenantId);
        List<FigmaSelection.Team> teams = new ArrayList<>();
        boolean found = false;
        for (FigmaSelection.Team t : current.teams()) {
            if (t.id().equals(teamId)) {
                teams.add(new FigmaSelection.Team(teamId, teamName, t.allProjects()));
                found = true;
            } else {
                teams.add(t);
            }
        }
        if (!found) {
            teams.add(new FigmaSelection.Team(teamId, teamName, false));
        }
        save(tenantId, new FigmaSelection(teams, current.projects()));
    }

    /** Removes a team and every project chosen from it. */
    @Transactional
    public void removeTeam(long tenantId, String teamId) {
        FigmaSelection current = selection(tenantId);
        save(tenantId, new FigmaSelection(
                current.teams().stream().filter(t -> !t.id().equals(teamId)).toList(),
                current.projects().stream().filter(p -> !teamId.equals(p.teamId())).toList()));
    }

    /** Replaces the selection. */
    @Transactional
    public void save(long tenantId, FigmaSelection selection) {
        Source source = sources.findOrCreate(tenantId, KIND, NAME, VISIBILITY);
        sources.setConfigList(tenantId, source.id(), TEAMS, GSON.toJson(selection.teams()));
        sources.setConfigList(tenantId, source.id(), PROJECTS, GSON.toJson(selection.projects()));
    }
}
