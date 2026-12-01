package com.tools0.web.admin;

import com.tools0.budget.BudgetService;
import com.tools0.slack.SlackMessengers;
import com.tools0.slack.SlackWorkspaces;
import com.tools0.tenant.Tenant;
import com.tools0.tenant.TenantService;
import com.tools0.web.StatusContributor;
import com.tools0.web.StatusContributor.ComponentStatus;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * The Start page: a company's onboarding checklist. Everything shown belongs to the signed-in admin's own tenant.
 * Who is an admin is decided in Zer0, not here.
 */
@Controller
public class StartController {

    static final String PAGE = "/admin/start";

    /** One place to add knowledge: where to go, and how it is doing. */
    public record SourceRow(String name, String anchor, ComponentStatus status) {}

    private static final List<String[]> SOURCES = List.of(new String[] {"Google Drive", "drive"},
            new String[] {"Linear", "linear"}, new String[] {"Trello", "trello"}, new String[] {"Grain", "grain"},
            new String[] {"Figma", "figma"},
            new String[] {"Slack history", "slack"}, new String[] {"Gmail", "gmail"});

    private final TenantService tenants;
    private final SlackWorkspaces workspaces;
    private final SlackMessengers messengers;
    private final BudgetService budget;
    private final List<StatusContributor> contributors;

    public StartController(TenantService tenants, SlackWorkspaces workspaces, SlackMessengers messengers,
            BudgetService budget, List<StatusContributor> contributors) {
        this.tenants = tenants;
        this.workspaces = workspaces;
        this.messengers = messengers;
        this.budget = budget;
        this.contributors = contributors;
    }

    @GetMapping(PAGE)
    public String page(AdminPrincipal admin, HttpServletRequest request, Model model) {
        long tenantId = admin.tenantId();
        Tenant tenant = tenants.findById(tenantId).orElseThrow(() -> new IllegalStateException("Unknown tenant"));
        model.addAttribute("csrf", AdminGuard.csrfToken(request.getSession()));
        model.addAttribute("tenantName", tenant.name());
        model.addAttribute("who", admin.displayName());

        Optional<SlackWorkspaces.Installation> installation = workspaces.forTenant(tenantId);
        model.addAttribute("slackTeam", installation.map(SlackWorkspaces.Installation::teamName).orElse(null));
        model.addAttribute("slackConnected", installation.isPresent());
        model.addAttribute("botName", installation.map(i -> botName(tenantId, i)).orElse(null));

        Map<String, ComponentStatus> byName = new HashMap<>();
        for (StatusContributor contributor : contributors) {
            try {
                ComponentStatus status = contributor.status(tenantId);
                byName.put(status.name(), status);
            } catch (RuntimeException e) {
                // That source simply shows as not set up.
            }
        }
        List<SourceRow> sources = new ArrayList<>();
        for (String[] source : SOURCES) {
            sources.add(new SourceRow(source[0], source[1],
                    byName.getOrDefault(source[0], ComponentStatus.off(source[0], "not set up"))));
        }
        model.addAttribute("sources", sources);

        BigDecimal spent = budget.spentThisMonth(tenantId);
        BigDecimal cap = budget.monthlyCap(tenantId);
        model.addAttribute("spent", spent);
        model.addAttribute("cap", cap);
        return "start";
    }

    /** The page a suspended company's admins are sent to. */
    @GetMapping("/admin/suspended")
    public Object suspended(HttpServletRequest request) {
        var view = com.tools0.web.slack.SlackInstallController.page(org.springframework.http.HttpStatus.FORBIDDEN, false,
                "This workspace is suspended", "This workspace is suspended, so tools0 is not answering questions.",
                "Contact whoever runs tools0 to have it switched back on.", null, null);
        view.addObject("csrf", AdminGuard.csrfToken(request.getSession()));
        return view;
    }

    private String botName(long tenantId, SlackWorkspaces.Installation installation) {
        try {
            String name = messengers.forTenant(tenantId).userDisplayName(installation.botUserId());
            return name == null || name.isBlank() ? "tools0" : name;
        } catch (RuntimeException e) {
            return "tools0";
        }
    }
}
