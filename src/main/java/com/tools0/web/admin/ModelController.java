package com.tools0.web.admin;

import com.tools0.agent.LlmClient;
import com.tools0.agent.ModelProviderStore;
import com.tools0.agent.OpenAiCompatibleLlmClient;
import com.tools0.config.Tools0Properties;
import com.tools0.crypto.TokenCipher;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.servlet.view.RedirectView;

/**
 * The Model page: which model provider the whole deployment uses. Anthropic (from the environment) or any
 * OpenAI-compatible endpoint. Only the operator may change it, because it applies to every tenant; in a
 * multi-company deployment a company's admin sees it read-only. When the deployment sets the model (TOOLS0_LLM_*),
 * the page shows that endpoint read-only and says so; nobody can change it here.
 */
@Controller
public class ModelController {

    static final String PAGE = "/admin/model";
    static final int MAX_FIELD = 500;
    static final String MANAGED = "The model is set by the deployment (TOOLS0_LLM_BASE_URL, TOOLS0_LLM_MODEL and "
            + "TOOLS0_LLM_API_KEY), so it cannot be changed on this page. Change or unset those settings and redeploy.";

    private final ModelProviderStore store;
    private final Tools0Properties props;
    private final TokenCipher cipher;
    private final LlmClient llm;

    public ModelController(ModelProviderStore store, Tools0Properties props, TokenCipher cipher, LlmClient llm) {
        this.store = store;
        this.props = props;
        this.cipher = cipher;
        this.llm = llm;
    }

    /**
     * The operator: in a single-company deployment, the admin signed in through Zer0 (there is only one workspace, so
     * they run the deployment). An admin of one company among several does not change the model for everyone.
     */
    boolean operator(AdminPrincipal admin) {
        return !props.multiTenant();
    }

    @GetMapping(PAGE)
    public String page(AdminPrincipal admin, HttpServletRequest request, Model model) {
        model.addAttribute("csrf", AdminGuard.csrfToken(request.getSession()));
        model.addAttribute("current", store.view());
        model.addAttribute("inUse", llm.activeModel());
        var view = store.view();
        model.addAttribute("changedAt", view.updatedAt() == null ? null
                : java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm 'UTC'", java.util.Locale.ENGLISH)
                        .withZone(java.time.ZoneOffset.UTC).format(view.updatedAt()));
        model.addAttribute("anthropicModel", props.anthropic() == null ? null : props.anthropic().model());
        model.addAttribute("anthropicConfigured", props.anthropic() != null && props.anthropic().configured());
        model.addAttribute("managedByDeployment", store.managedByDeployment());
        model.addAttribute("deployment", store.deployment().orElse(null));
        model.addAttribute("canEdit", operator(admin) && !store.managedByDeployment());
        model.addAttribute("canStoreKey", cipher.available());
        return "model";
    }

    @PostMapping(PAGE)
    public RedirectView save(AdminPrincipal admin,
            @RequestParam(name = "provider", defaultValue = "") String provider,
            @RequestParam(name = "baseUrl", defaultValue = "") String baseUrl,
            @RequestParam(name = "model", defaultValue = "") String modelName,
            @RequestParam(name = "apiKey", defaultValue = "") String apiKey,
            @RequestParam(name = "clearKey", defaultValue = "false") boolean clearKey,
            @RequestParam(name = "inputPrice", defaultValue = "0") String inputPrice,
            @RequestParam(name = "outputPrice", defaultValue = "0") String outputPrice,
            @RequestParam(name = "action", defaultValue = "save") String action,
            RedirectAttributes flash) {
        if (!operator(admin)) {
            flash.addFlashAttribute("error", "Only the operator can change the model, because it "
                    + "applies to every workspace.");
            return to();
        }
        if (store.managedByDeployment()) {
            flash.addFlashAttribute("error", MANAGED + " Nothing was changed.");
            return to();
        }
        if (ModelProviderStore.ANTHROPIC.equals(provider)) {
            if (props.anthropic() == null || !props.anthropic().configured()) {
                flash.addFlashAttribute("error", "No Anthropic key is set in the environment "
                        + "(TOOLS0_ANTHROPIC_API_KEY), so tools0 cannot use Anthropic. Nothing was changed.");
                return to();
            }
            store.useAnthropic(admin.displayName());
            flash.addFlashAttribute("notice", "Saved. tools0 now uses Anthropic (" + props.anthropic().model()
                    + "). Every process picks this up within 15 seconds.");
            return to();
        }
        if (!ModelProviderStore.OPENAI.equals(provider)) {
            flash.addFlashAttribute("error", "Choose a provider.");
            return to();
        }
        String url = baseUrl.strip();
        String name = modelName.strip();
        String validation = validate(url, name, apiKey, inputPrice, outputPrice);
        if (validation != null) {
            flash.addFlashAttribute("error", validation + " Nothing was changed.");
            return to();
        }
        String key = apiKey.strip();
        BigDecimal in = new BigDecimal(inputPrice.strip());
        BigDecimal out = new BigDecimal(outputPrice.strip());

        if ("test".equals(action)) {
            String testKey = key.isEmpty() && !clearKey ? store.storedKey() : key;
            String failure = test(url, name, testKey);
            flash.addFlashAttribute(failure == null ? "notice" : "error", failure == null
                    ? "Test passed: " + name + " at " + url + " answered and called a tool. Not saved yet."
                    : "Test failed: " + failure);
            return to();
        }
        if (!key.isEmpty() && !cipher.available()) {
            flash.addFlashAttribute("error", "The API key cannot be stored: TOOLS0_ENCRYPTION_KEY is not set. "
                    + "Nothing was changed.");
            return to();
        }
        store.useOpenAi(url, name, clearKey ? "" : key.isEmpty() ? null : key, in, out, admin.displayName());
        String warning = in.signum() == 0 && out.signum() == 0
                ? " Prices are 0, so this model's use is not counted against the monthly budget." : "";
        flash.addFlashAttribute("notice", "Saved. tools0 now uses " + name + " at " + url
                + ". Every process picks this up within 15 seconds." + warning);
        return to();
    }

    static String validate(String url, String name, String apiKey, String inputPrice, String outputPrice) {
        if (url.isEmpty() || name.isEmpty()) {
            return "The base URL and the model are both needed.";
        }
        if (url.length() > MAX_FIELD || name.length() > MAX_FIELD || apiKey.length() > 4 * MAX_FIELD) {
            return "One of the fields is too long.";
        }
        try {
            URI uri = URI.create(url);
            if (!("https".equals(uri.getScheme()) || "http".equals(uri.getScheme())) || uri.getHost() == null) {
                return "The base URL must start with https:// (or http:// for a server on your own network).";
            }
        } catch (IllegalArgumentException e) {
            return "The base URL is not a valid URL.";
        }
        try {
            BigDecimal in = new BigDecimal(inputPrice.strip());
            BigDecimal out = new BigDecimal(outputPrice.strip());
            if (in.signum() < 0 || out.signum() < 0) {
                return "Prices cannot be negative.";
            }
        } catch (NumberFormatException e) {
            return "Prices must be numbers, in USD per million tokens (for example 0.15).";
        }
        return null;
    }

    /** Null when one small tool call works; otherwise what went wrong (never the key). */
    static String test(String url, String name, String key) {
        try {
            LlmClient.ToolSpec ping = new LlmClient.ToolSpec("reply", "Reply to the user.",
                    Map.of("text", Map.of("type", "string")), List.of("text"), true);
            LlmClient.LlmTurn turn = new OpenAiCompatibleLlmClient(url, name, key)
                    .oneShot("You are a connection test. Call the reply tool.", "Say OK.", ping);
            if (turn.toolCalls().isEmpty()) {
                return "the model answered but did not call a tool. tools0 needs a model that supports tool "
                        + "(function) calling.";
            }
            return null;
        } catch (LlmClient.LlmException e) {
            return e.type() + ": " + e.getMessage();
        } catch (RuntimeException e) {
            return e.getClass().getSimpleName();
        }
    }

    private static RedirectView to() {
        RedirectView view = new RedirectView(PAGE, true);
        view.setExpandUriTemplateVariables(false);
        view.setExposeModelAttributes(false);
        return view;
    }
}
