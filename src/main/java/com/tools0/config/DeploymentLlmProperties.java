package com.tools0.config;

import java.math.BigDecimal;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * An OpenAI-compatible model endpoint set by the deployment (TOOLS0_LLM_BASE_URL, TOOLS0_LLM_MODEL,
 * TOOLS0_LLM_API_KEY and the two TOOLS0_LLM_*_PRICE settings). When the base URL, the model and the key are all set,
 * this endpoint is the model for the whole deployment and the Model page shows it read-only: it outranks whatever was
 * chosen on that page. When any of the three is missing it is ignored and nothing changes.
 *
 * @param inputPricePerMtok  USD per million input tokens, for the monthly budget
 * @param outputPricePerMtok USD per million output tokens, for the monthly budget
 */
@ConfigurationProperties(prefix = "tools0.llm")
public record DeploymentLlmProperties(String baseUrl, String model, String apiKey, BigDecimal inputPricePerMtok,
        BigDecimal outputPricePerMtok) {

    /** None of it set. */
    public static final DeploymentLlmProperties NONE = new DeploymentLlmProperties(null, null, null, null, null);

    /** True when base URL, model and key are all set, so the deployment decides the model. */
    public boolean configured() {
        return hasText(baseUrl) && hasText(model) && hasText(apiKey);
    }

    /** True when some but not all of base URL, model and key are set (a likely mistake, worth a warning). */
    public boolean partlyConfigured() {
        return !configured() && (hasText(baseUrl) || hasText(model) || hasText(apiKey));
    }

    public BigDecimal inputPrice() {
        return inputPricePerMtok == null ? BigDecimal.ZERO : inputPricePerMtok;
    }

    public BigDecimal outputPrice() {
        return outputPricePerMtok == null ? BigDecimal.ZERO : outputPricePerMtok;
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }
}
