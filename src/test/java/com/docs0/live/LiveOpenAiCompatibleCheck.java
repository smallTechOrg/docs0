package com.docs0.live;

import com.docs0.agent.ModelProviderStore;
import java.math.BigDecimal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/**
 * The live answering check again, but through the OpenAI-compatible client. By default it points at Anthropic's own
 * OpenAI-compatible endpoint with the Anthropic key, so no second provider account is needed; set
 * DOCS0_OPENAI_BASE_URL, DOCS0_OPENAI_MODEL and DOCS0_OPENAI_API_KEY to try another provider.
 */
@EnabledIfEnvironmentVariable(named = "DOCS0_LIVE", matches = "1")
@TestPropertySource(properties = "docs0.encryption-key=ZG9jczAtdGVzdC1rZXktMzItYnl0ZXMtbG9uZyEhISE=")
class LiveOpenAiCompatibleCheck extends LiveAgentCheck {

    @Autowired
    ModelProviderStore store;

    @BeforeEach
    void useOpenAiCompatible() {
        var env = System.getenv();
        store.useOpenAi(env.getOrDefault("DOCS0_OPENAI_BASE_URL", "https://api.anthropic.com/v1/"),
                env.getOrDefault("DOCS0_OPENAI_MODEL", "claude-sonnet-5-5"),
                env.getOrDefault("DOCS0_OPENAI_API_KEY", env.getOrDefault("DOCS0_ANTHROPIC_API_KEY", "")),
                new BigDecimal("3"), new BigDecimal("15"), "live check");
    }

    @AfterEach
    void backToAnthropic() {
        jdbc.sql("DELETE FROM model_provider").update();
        store.invalidate();
    }
}
