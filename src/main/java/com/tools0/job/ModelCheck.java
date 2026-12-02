package com.tools0.job;

import com.tools0.agent.LlmClient;
import com.tools0.budget.UsageLog;
import com.tools0.tenant.Tenant;
import com.tools0.tenant.TenantService;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The {@code --tools0.job=model-check} job: one tiny tool call through the model the deployment uses right now (the
 * same routing as answers: TOOLS0_LLM_*, the Model page, or Anthropic), recorded in the usage log like any other model
 * call so it shows on the Costs page and counts toward the budget. It proves the model works end to end after a
 * provider change without waiting for someone to ask a question. Run it as a one-off execution of the sync job:
 * {@code gcloud run jobs execute tools0-sync --args=--tools0.job=model-check}.
 */
@Component
public class ModelCheck {

    private static final Logger log = LoggerFactory.getLogger(ModelCheck.class);

    static final LlmClient.ToolSpec REPLY = new LlmClient.ToolSpec("reply", "Reply to the user.",
            Map.of("text", Map.of("type", "string")), List.of("text"), true);

    private final LlmClient llm;
    private final TenantService tenants;
    private final UsageLog usage;

    public ModelCheck(LlmClient llm, TenantService tenants, UsageLog usage) {
        this.llm = llm;
        this.tenants = tenants;
        this.usage = usage;
    }

    /**
     * Makes the call and records it for the given tenant (default: the first active one). Throws when the model does
     * not answer with a tool call, so the job fails visibly.
     */
    public void run(JobRunner.Job job) {
        List<Tenant> active = tenants.active();
        Tenant tenant = job.tenantId().isPresent()
                ? active.stream().filter(t -> t.id() == job.tenantId().getAsLong()).findFirst().orElse(null)
                : active.stream().findFirst().orElse(null);
        if (tenant == null) {
            throw new IllegalStateException("No active tenant to record the model check for");
        }
        String model = llm.activeModel();
        LlmClient.LlmTurn turn;
        try {
            turn = llm.oneShot("You are a connection check. Call the reply tool.", "Say OK.", REPLY);
        } catch (LlmClient.LlmException e) {
            // The type and the endpoint's own message; neither carries the key.
            log.error("Model check failed: model={} type={} message={}", model, e.type(), e.getMessage());
            throw e;
        }
        BigDecimal cost = llm.costOf(turn.inputTokens(), turn.outputTokens());
        usage.record(tenant.id(), UsageLog.MODEL_CHECK, turn.inputTokens(), turn.outputTokens(), cost);
        log.info("Model check: tenant={} model={} toolCalls={} inputTokens={} outputTokens={} costUsd={}", tenant.id(),
                model, turn.toolCalls().size(), turn.inputTokens(), turn.outputTokens(), cost);
        if (turn.toolCalls().isEmpty()) {
            throw new IllegalStateException("The model answered without calling the tool");
        }
    }
}
