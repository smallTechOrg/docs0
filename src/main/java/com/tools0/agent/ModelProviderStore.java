package com.tools0.agent;

import com.tools0.config.DeploymentLlmProperties;
import com.tools0.crypto.TokenCipher;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The operator's choice of model provider, one row for the whole deployment. Read through a short cache so a change
 * made on the Model page reaches every process (the web service and the Cloud Run jobs) within seconds, with no
 * redeploy.
 *
 * <p>The deployment can decide instead: when TOOLS0_LLM_BASE_URL, TOOLS0_LLM_MODEL and TOOLS0_LLM_API_KEY are all set
 * ({@link DeploymentLlmProperties}), that endpoint is used and the stored row is ignored until they are unset again.
 */
@Component
public class ModelProviderStore {

    private static final Logger log = LoggerFactory.getLogger(ModelProviderStore.class);
    static final Duration CACHE = Duration.ofSeconds(15);

    public static final String ANTHROPIC = "anthropic";
    public static final String OPENAI = "openai";

    /**
     * An OpenAI-compatible endpoint. {@code apiKey} is decrypted; it may be empty for endpoints that take no key
     * (a local server).
     */
    public record OpenAiSettings(String baseUrl, String model, String apiKey, BigDecimal inputPricePerMtok,
            BigDecimal outputPricePerMtok) {

        public BigDecimal cost(long inputTokens, long outputTokens) {
            return BigDecimal.valueOf(inputTokens).multiply(inputPricePerMtok)
                    .add(BigDecimal.valueOf(outputTokens).multiply(outputPricePerMtok))
                    .divide(BigDecimal.valueOf(1_000_000), 6, java.math.RoundingMode.HALF_UP);
        }

        /** Without the key, so a log line or an error can never carry it. */
        @Override
        public String toString() {
            return "OpenAiSettings[baseUrl=" + baseUrl + ", model=" + model + ", apiKey="
                    + (apiKey == null || apiKey.isEmpty() ? "none" : "***") + ", inputPricePerMtok=" + inputPricePerMtok
                    + ", outputPricePerMtok=" + outputPricePerMtok + "]";
        }
    }

    /** What the Model page shows: never the key itself, only whether one is stored and its last four characters. */
    public record View(String provider, String baseUrl, String model, boolean hasKey, String keyHint,
            BigDecimal inputPricePerMtok, BigDecimal outputPricePerMtok, Instant updatedAt, String updatedBy) {}

    private final JdbcClient jdbc;
    private final TokenCipher cipher;
    private final Clock clock;
    private final Optional<OpenAiSettings> deployment;
    private volatile Instant loadedAt = Instant.EPOCH;
    private volatile Optional<OpenAiSettings> cached = Optional.empty();

    @Autowired
    public ModelProviderStore(JdbcClient jdbc, TokenCipher cipher, DeploymentLlmProperties deployment) {
        this(jdbc, cipher, deployment, Clock.systemUTC());
    }

    ModelProviderStore(JdbcClient jdbc, TokenCipher cipher, DeploymentLlmProperties deployment, Clock clock) {
        this.jdbc = jdbc;
        this.cipher = cipher;
        this.clock = clock;
        DeploymentLlmProperties d = deployment == null ? DeploymentLlmProperties.NONE : deployment;
        this.deployment = d.configured()
                ? Optional.of(new OpenAiSettings(d.baseUrl().strip(), d.model().strip(), d.apiKey().strip(),
                        d.inputPrice(), d.outputPrice()))
                : Optional.empty();
        if (d.configured()) {
            log.info("Model set by the deployment (TOOLS0_LLM_*): {} at {}; the Model page is read-only",
                    d.model().strip(), d.baseUrl().strip());
        } else if (d.partlyConfigured()) {
            log.warn("TOOLS0_LLM_BASE_URL, TOOLS0_LLM_MODEL and TOOLS0_LLM_API_KEY are not all set, so they are "
                    + "ignored and the Model page decides the model");
        }
    }

    /** The endpoint the deployment set (TOOLS0_LLM_*); empty when the deployment leaves the choice to the Model page. */
    public Optional<OpenAiSettings> deployment() {
        return deployment;
    }

    /** True when the deployment decides the model, so the Model page cannot change it. */
    public boolean managedByDeployment() {
        return deployment.isPresent();
    }

    /**
     * The OpenAI-compatible endpoint in use: the deployment's when set, else the one the operator chose on the Model
     * page; empty means Anthropic from the environment.
     */
    public Optional<OpenAiSettings> openAi() {
        if (deployment.isPresent()) {
            return deployment;
        }
        Instant now = clock.instant();
        if (Duration.between(loadedAt, now).compareTo(CACHE) < 0) {
            return cached;
        }
        Optional<OpenAiSettings> fresh;
        try {
            fresh = load();
        } catch (RuntimeException e) {
            // A database hiccup must not switch providers under a running deployment: keep what we had.
            log.warn("Model provider setting could not be read; keeping the previous one: {}", e.toString());
            return cached;
        }
        cached = fresh;
        loadedAt = now;
        return fresh;
    }

    private Optional<OpenAiSettings> load() {
        return jdbc.sql("""
                        SELECT provider, base_url, model, api_key_encrypted, input_price_per_mtok, output_price_per_mtok
                        FROM model_provider WHERE id = 1
                        """)
                .query((rs, n) -> {
                    if (!OPENAI.equals(rs.getString("provider"))) {
                        return null;
                    }
                    String encrypted = rs.getString("api_key_encrypted");
                    String key = "";
                    if (encrypted != null && !encrypted.isEmpty()) {
                        try {
                            key = cipher.decrypt(encrypted);
                        } catch (RuntimeException e) {
                            log.warn("Stored model API key cannot be decrypted (was TOOLS0_ENCRYPTION_KEY changed?)");
                        }
                    }
                    return new OpenAiSettings(rs.getString("base_url"), rs.getString("model"), key,
                            rs.getBigDecimal("input_price_per_mtok"), rs.getBigDecimal("output_price_per_mtok"));
                })
                .optional();
    }

    public View view() {
        return jdbc.sql("""
                        SELECT provider, base_url, model, api_key_encrypted, input_price_per_mtok,
                               output_price_per_mtok, updated_at, updated_by
                        FROM model_provider WHERE id = 1
                        """)
                .query((rs, n) -> {
                    String encrypted = rs.getString("api_key_encrypted");
                    String hint = null;
                    if (encrypted != null && !encrypted.isEmpty()) {
                        try {
                            String key = cipher.decrypt(encrypted);
                            hint = key.length() > 8 ? key.substring(key.length() - 4) : null;
                        } catch (RuntimeException e) {
                            hint = null;
                        }
                    }
                    return new View(rs.getString("provider"), rs.getString("base_url"), rs.getString("model"),
                            encrypted != null && !encrypted.isEmpty(), hint, rs.getBigDecimal("input_price_per_mtok"),
                            rs.getBigDecimal("output_price_per_mtok"), rs.getTimestamp("updated_at").toInstant(),
                            rs.getString("updated_by"));
                })
                .optional()
                .orElse(new View(ANTHROPIC, null, null, false, null, BigDecimal.ZERO, BigDecimal.ZERO, null, null));
    }

    /** Switches back to Anthropic from the environment. The OpenAI-compatible details are kept for next time. */
    public void useAnthropic(String by) {
        jdbc.sql("""
                        INSERT INTO model_provider (id, provider, updated_by) VALUES (1, 'anthropic', :by)
                        ON CONFLICT (id) DO UPDATE SET provider = 'anthropic', updated_at = now(), updated_by = :by
                        """)
                .param("by", by)
                .update();
        invalidate();
    }

    /**
     * Uses an OpenAI-compatible endpoint. A null {@code apiKey} keeps the stored key; an empty one removes it.
     */
    public void useOpenAi(String baseUrl, String model, String apiKey, BigDecimal inputPrice, BigDecimal outputPrice,
            String by) {
        String encrypted = apiKey == null ? null : apiKey.isEmpty() ? "" : cipher.encrypt(apiKey);
        jdbc.sql("""
                        INSERT INTO model_provider (id, provider, base_url, model, api_key_encrypted,
                                                    input_price_per_mtok, output_price_per_mtok, updated_by)
                        VALUES (1, 'openai', :baseUrl, :model, :key, :in, :out, :by)
                        ON CONFLICT (id) DO UPDATE SET provider = 'openai', base_url = :baseUrl, model = :model,
                            api_key_encrypted = coalesce(:key, model_provider.api_key_encrypted),
                            input_price_per_mtok = :in, output_price_per_mtok = :out,
                            updated_at = now(), updated_by = :by
                        """)
                .param("baseUrl", baseUrl)
                .param("model", model)
                .param("key", encrypted)
                .param("in", inputPrice)
                .param("out", outputPrice)
                .param("by", by)
                .update();
        invalidate();
    }

    /** The decrypted stored key, for a test call made with a form that left the key blank ("keep"). */
    public String storedKey() {
        return jdbc.sql("SELECT api_key_encrypted FROM model_provider WHERE id = 1")
                .query(String.class)
                .optional()
                .filter(e -> e != null && !e.isEmpty())
                .map(cipher::decrypt)
                .orElse("");
    }

    public void invalidate() {
        loadedAt = Instant.EPOCH;
    }
}
