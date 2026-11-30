package com.tools0.live;

import com.tools0.agent.ModelProviderStore;
import java.math.BigDecimal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/**
 * The live answering check again, but through the OpenAI-compatible client. By default it points at Anthropic's own
 * OpenAI-compatible endpoint with the Anthropic key, so no second provider account is needed; set
 * TOOLS0_OPENAI_BASE_URL, TOOLS0_OPENAI_MODEL and TOOLS0_OPENAI_API_KEY to try another provider.
 */
@EnabledIfEnvironmentVariable(named = "TOOLS0_LIVE", matches = "1")
@TestPropertySource(properties = "tools0.encryption-key=dG9vbHMwLXRlc3Qta2V5LTMyLWJ5dGVzLWxvbmchISE=")
class LiveOpenAiCompatibleCheck extends LiveAgentCheck {

    @Autowired
    ModelProviderStore store;

    @BeforeEach
    void useOpenAiCompatible() {
        var env = System.getenv();
        store.useOpenAi(env.getOrDefault("TOOLS0_OPENAI_BASE_URL", "https://api.anthropic.com/v1/"),
                env.getOrDefault("TOOLS0_OPENAI_MODEL", "claude-sonnet-5-5"),
                env.getOrDefault("TOOLS0_OPENAI_API_KEY", env.getOrDefault("TOOLS0_ANTHROPIC_API_KEY", "")),
                new BigDecimal("3"), new BigDecimal("15"), "live check");
    }

    @AfterEach
    void backToAnthropic() {
        jdbc.sql("DELETE FROM model_provider").update();
        store.invalidate();
    }
}
