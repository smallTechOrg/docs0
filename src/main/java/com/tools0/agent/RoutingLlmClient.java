package com.tools0.agent;

import com.tools0.config.Tools0Properties;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * The model tools0 talks to: the OpenAI-compatible endpoint the deployment set (TOOLS0_LLM_*), else the one the
 * operator chose on the Model page, else Anthropic from the environment. Decided on every call (through {@link ModelProviderStore}'s short cache), so a switch takes effect
 * within seconds. A conversation that has started keeps the provider it started with.
 */
@Component
public class RoutingLlmClient implements LlmClient {

    private final ModelProviderStore store;
    private final Tools0Properties.Anthropic anthropicSettings;
    private final AnthropicLlmClient anthropic;
    private volatile Built built;

    private record Built(ModelProviderStore.OpenAiSettings settings, OpenAiCompatibleLlmClient client) {}

    public RoutingLlmClient(ModelProviderStore store, Tools0Properties props) {
        this.store = store;
        this.anthropicSettings = props.anthropic();
        this.anthropic = new AnthropicLlmClient(props);
    }

    @Override
    public LlmSession start(String systemPrompt, List<ToolSpec> tools) {
        return active().start(systemPrompt, tools);
    }

    @Override
    public LlmTurn oneShot(String systemPrompt, String userText, ToolSpec tool) {
        return active().oneShot(systemPrompt, userText, tool);
    }

    @Override
    public BigDecimal costOf(long inputTokens, long outputTokens) {
        Optional<ModelProviderStore.OpenAiSettings> openAi = store.openAi();
        if (openAi.isPresent()) {
            return openAi.get().cost(inputTokens, outputTokens);
        }
        return anthropicSettings == null ? BigDecimal.ZERO : anthropicSettings.cost(inputTokens, outputTokens);
    }

    @Override
    public String activeModel() {
        String origin = store.managedByDeployment() ? " (OpenAI-compatible, set by the deployment)"
                : " (OpenAI-compatible)";
        return store.openAi()
                .map(s -> s.model() + origin)
                .orElse(anthropicSettings == null ? null : anthropicSettings.model());
    }

    @Override
    public Boolean ready() {
        Optional<ModelProviderStore.OpenAiSettings> openAi = store.openAi();
        if (openAi.isPresent()) {
            return hasText(openAi.get().baseUrl()) && hasText(openAi.get().model());
        }
        return anthropicSettings != null && anthropicSettings.configured();
    }

    private LlmClient active() {
        Optional<ModelProviderStore.OpenAiSettings> openAi = store.openAi();
        if (openAi.isEmpty()) {
            return anthropic;
        }
        Built current = built;
        if (current == null || !Objects.equals(current.settings(), openAi.get())) {
            ModelProviderStore.OpenAiSettings s = openAi.get();
            current = new Built(s, new OpenAiCompatibleLlmClient(s.baseUrl(), s.model(), s.apiKey()));
            built = current;
        }
        return current.client();
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }
}
