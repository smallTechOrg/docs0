package com.tools0.crypto;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Finishes a rotation of TOOLS0_ENCRYPTION_KEY. While TOOLS0_ENCRYPTION_KEY_PREVIOUS is set, every start rewrites each
 * stored ciphertext that only the previous key can decrypt so that it is encrypted with the current key. One
 * transaction per table; rows are locked while they are rewritten, so the service and the jobs can run it at the same
 * time. Idempotent: values already under the current key are left alone, and so are values neither key can decrypt
 * (they are counted). Only counts are logged, never a value or a key.
 */
@Component
public class KeyRotation implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(KeyRotation.class);

    /** Every table and column that holds TokenCipher output. A new encrypted column must be added here. */
    public static final List<Column> COLUMNS = List.of(
            new Column("source_credential", "encrypted_refresh_token"),
            new Column("source_credential", "encrypted_secret"),
            new Column("slack_installation", "encrypted_bot_token"),
            new Column("model_provider", "api_key_encrypted"));

    /** A column holding ciphertext; every listed table has an {@code id} primary key. */
    public record Column(String table, String column) {}

    /** What one pass did to one column. */
    public record Result(Column column, int reencrypted, int alreadyCurrent, int unreadable) {}

    private final JdbcClient jdbc;
    private final TokenCipher cipher;
    private final TransactionOperations transactions;

    @Autowired
    public KeyRotation(JdbcClient jdbc, TokenCipher cipher, PlatformTransactionManager transactionManager) {
        this(jdbc, cipher, new TransactionTemplate(transactionManager));
    }

    KeyRotation(JdbcClient jdbc, TokenCipher cipher, TransactionOperations transactions) {
        this.jdbc = jdbc;
        this.cipher = cipher;
        this.transactions = transactions;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!cipher.hasPreviousKey()) {
            return;
        }
        if (!cipher.available()) {
            log.warn("TOOLS0_ENCRYPTION_KEY_PREVIOUS is set but TOOLS0_ENCRYPTION_KEY is not: nothing is re-encrypted");
            return;
        }
        reencryptAll();
    }

    /** Re-encrypts every listed column under the current key. Needs both keys. */
    public List<Result> reencryptAll() {
        Map<String, List<Column>> byTable = new LinkedHashMap<>();
        for (Column c : COLUMNS) {
            byTable.computeIfAbsent(c.table(), t -> new ArrayList<>()).add(c);
        }
        List<Result> results = new ArrayList<>();
        int reencrypted = 0;
        int unreadable = 0;
        for (List<Column> columns : byTable.values()) {
            List<Result> table = transactions.execute(status -> {
                List<Result> out = new ArrayList<>();
                for (Column c : columns) {
                    out.add(reencrypt(c));
                }
                return out;
            });
            for (Result r : table) {
                log.info("Key rotation: {}.{}: re-encrypted {}, already on the current key {}, "
                                + "unreadable with either key (left untouched) {}",
                        r.column().table(), r.column().column(), r.reencrypted(), r.alreadyCurrent(), r.unreadable());
                reencrypted += r.reencrypted();
                unreadable += r.unreadable();
            }
            results.addAll(table);
        }
        log.info("Key rotation done: re-encrypted {} value(s) with TOOLS0_ENCRYPTION_KEY; {} value(s) unreadable with "
                + "either key were left untouched. Every stored value is now under the current key except those, so "
                + "TOOLS0_ENCRYPTION_KEY_PREVIOUS can be removed.", reencrypted, unreadable);
        return results;
    }

    private Result reencrypt(Column c) {
        // Table and column names come from the constant list above, never from input.
        List<Row> rows = jdbc.sql("SELECT id, " + c.column() + " AS value FROM " + c.table()
                        + " WHERE " + c.column() + " IS NOT NULL AND " + c.column() + " <> '' ORDER BY id FOR UPDATE")
                .query((rs, n) -> new Row(rs.getLong("id"), rs.getString("value"))).list();
        int reencrypted = 0;
        int current = 0;
        int unreadable = 0;
        for (Row row : rows) {
            switch (cipher.keyFor(row.value())) {
                case CURRENT -> current++;
                case NONE -> unreadable++;
                case PREVIOUS -> {
                    String rewritten = cipher.encrypt(cipher.decrypt(row.value()));
                    jdbc.sql("UPDATE " + c.table() + " SET " + c.column() + " = :value WHERE id = :id")
                            .param("value", rewritten).param("id", row.id()).update();
                    reencrypted++;
                }
            }
        }
        return new Result(c, reencrypted, current, unreadable);
    }

    private record Row(long id, String value) {}
}
