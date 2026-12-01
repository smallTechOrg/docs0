package com.tools0.crypto;

import static org.assertj.core.api.Assertions.assertThat;

import com.tools0.TestDatabase;
import com.tools0.slack.SlackWorkspaces;
import com.tools0.source.SourceCredentialRepository;
import com.tools0.source.SourceRepository;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;

/** Rotating TOOLS0_ENCRYPTION_KEY: every stored ciphertext ends up under the new key, and nothing else changes. */
class KeyRotationTest {

    private static final String OLD_KEY = key('o');
    private static final String NEW_KEY = key('n');
    private static final String UNRELATED_KEY = key('u');

    private final JdbcClient jdbc = TestDatabase.jdbc();
    private final TokenCipher oldCipher = new TokenCipher(OLD_KEY);
    private final TokenCipher rotating = new TokenCipher(NEW_KEY, OLD_KEY);
    private final TokenCipher newOnly = new TokenCipher(NEW_KEY);
    private long tenant;
    private long driveSource;
    private long linearSource;

    private static String key(char fill) {
        return Base64.getEncoder().encodeToString(String.valueOf(fill).repeat(32).getBytes(StandardCharsets.US_ASCII));
    }

    @BeforeEach
    void setUp() {
        tenant = TestDatabase.resetWithTenant();
        jdbc.sql("DELETE FROM model_provider").update();
        SourceRepository sources = new SourceRepository(jdbc);
        driveSource = sources.findOrCreate(tenant, "GOOGLE_DRIVE", "Google Drive", "SHARED").id();
        linearSource = sources.findOrCreate(tenant, "LINEAR", "Linear", "SHARED").id();
    }

    @AfterEach
    void tearDown() {
        jdbc.sql("DELETE FROM model_provider").update();
    }

    private KeyRotation rotation(TokenCipher cipher) {
        return new KeyRotation(jdbc, cipher, TransactionOperations.withoutTransaction());
    }

    private String value(String table, String column) {
        return jdbc.sql("SELECT " + column + " FROM " + table + " WHERE " + column + " IS NOT NULL").query(String.class).single();
    }

    private static KeyRotation.Result result(List<KeyRotation.Result> results, String table, String column) {
        return results.stream()
                .filter(r -> r.column().table().equals(table) && r.column().column().equals(column))
                .findFirst().orElseThrow();
    }

    @Test
    void everyEncryptedColumnIsRewrittenUnderTheNewKeyAndASecondPassChangesNothing() {
        SourceCredentialRepository credentials = new SourceCredentialRepository(jdbc);
        credentials.save(tenant, driveSource, "a@example.com", oldCipher.encrypt("refresh-token"));
        credentials.saveSecret(tenant, linearSource, "Acme", oldCipher.encrypt("{\"apiKey\":\"lin_api_x\"}"));
        new SlackWorkspaces(jdbc, oldCipher).register(tenant, "T_ROT", "Rotation", "xoxb-bot-token", "UBOT", "admin",
                "chat:write");
        jdbc.sql("INSERT INTO model_provider (id, provider, base_url, model, api_key_encrypted) "
                        + "VALUES (1, 'openai', 'https://llm.example.com', 'm', :key)")
                .param("key", oldCipher.encrypt("sk-model-key")).update();

        List<KeyRotation.Result> first = rotation(rotating).reencryptAll();

        assertThat(first).hasSize(KeyRotation.COLUMNS.size());
        assertThat(first).allSatisfy(r -> {
            assertThat(r.reencrypted()).as(r.column().toString()).isEqualTo(1);
            assertThat(r.unreadable()).isZero();
        });
        // The new key alone now reads everything; the old key alone reads nothing.
        assertThat(newOnly.decrypt(value("source_credential", "encrypted_refresh_token"))).isEqualTo("refresh-token");
        assertThat(newOnly.decrypt(value("source_credential", "encrypted_secret"))).contains("lin_api_x");
        assertThat(newOnly.decrypt(value("slack_installation", "encrypted_bot_token"))).isEqualTo("xoxb-bot-token");
        assertThat(newOnly.decrypt(value("model_provider", "api_key_encrypted"))).isEqualTo("sk-model-key");
        for (KeyRotation.Column c : KeyRotation.COLUMNS) {
            assertThat(oldCipher.keyFor(value(c.table(), c.column()))).as(c.toString())
                    .isEqualTo(TokenCipher.KeyMatch.NONE);
        }

        String before = value("slack_installation", "encrypted_bot_token");
        List<KeyRotation.Result> second = rotation(rotating).reencryptAll();

        assertThat(second).allSatisfy(r -> {
            assertThat(r.reencrypted()).isZero();
            assertThat(r.alreadyCurrent()).isEqualTo(1);
        });
        assertThat(value("slack_installation", "encrypted_bot_token")).isEqualTo(before);
    }

    @Test
    void aValueNeitherKeyCanReadIsLeftUntouchedAndCounted() {
        SourceCredentialRepository credentials = new SourceCredentialRepository(jdbc);
        String foreign = new TokenCipher(UNRELATED_KEY).encrypt("refresh-token");
        credentials.save(tenant, driveSource, "a@example.com", foreign);
        credentials.save(tenant, linearSource, "b@example.com", oldCipher.encrypt("other-token"));
        jdbc.sql("INSERT INTO model_provider (id, provider, api_key_encrypted) VALUES (1, 'openai', '')").update();

        List<KeyRotation.Result> results = rotation(rotating).reencryptAll();

        KeyRotation.Result refresh = result(results, "source_credential", "encrypted_refresh_token");
        assertThat(refresh.reencrypted()).isEqualTo(1);
        assertThat(refresh.unreadable()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT encrypted_refresh_token FROM source_credential WHERE source_id = :s")
                .param("s", driveSource).query(String.class).single()).isEqualTo(foreign);
        // An empty stored key (the provider's "no key") is not ciphertext and is skipped.
        KeyRotation.Result model = result(results, "model_provider", "api_key_encrypted");
        assertThat(model.reencrypted() + model.alreadyCurrent() + model.unreadable()).isZero();
        assertThat(value("model_provider", "api_key_encrypted")).isEmpty();
    }

    @Test
    void withoutAPreviousKeyTheStartupRunnerDoesNothing() throws Exception {
        String stored = oldCipher.encrypt("refresh-token");
        new SourceCredentialRepository(jdbc).save(tenant, driveSource, "a@example.com", stored);

        rotation(newOnly).run(null);

        assertThat(value("source_credential", "encrypted_refresh_token")).isEqualTo(stored);
    }

    @Test
    void theStartupRunnerRotatesWhenAPreviousKeyIsSet() throws Exception {
        new SourceCredentialRepository(jdbc).save(tenant, driveSource, "a@example.com", oldCipher.encrypt("rt"));

        rotation(rotating).run(null);

        assertThat(newOnly.decrypt(value("source_credential", "encrypted_refresh_token"))).isEqualTo("rt");
    }
}
