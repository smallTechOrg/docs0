package com.tools0.web.admin;

import com.tools0.mcp.McpTokens;
import com.tools0.tenant.TenantService;
import jakarta.servlet.http.HttpServletRequest;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.servlet.view.RedirectView;

/** The Agents page: tokens that let other agents (Zer0) use tools0 over MCP. */
@Controller
public class AgentsController {

    static final String PAGE = "/admin/agents";
    static final int MAX_NAME = 80;
    private static final DateTimeFormatter WHEN =
            DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm 'UTC'", Locale.ENGLISH).withZone(ZoneOffset.UTC);

    public record Row(long id, String name, String hint, String createdBy, String created, String lastUsed,
            boolean revoked) {}

    private final McpTokens tokens;
    private final TenantService tenants;
    private final String publicUrl;

    public AgentsController(McpTokens tokens, TenantService tenants,
            @Value("${tools0.public-url:}") String publicUrl) {
        this.tokens = tokens;
        this.tenants = tenants;
        this.publicUrl = publicUrl;
    }

    @GetMapping(PAGE)
    public String page(AdminPrincipal admin, HttpServletRequest request, Model model) {
        List<Row> rows = tokens.list(admin.tenantId()).stream()
                .map(t -> new Row(t.id(), t.name(), t.hint(), t.createdBy(), WHEN.format(t.createdAt()),
                        t.lastUsedAt() == null ? "never" : WHEN.format(t.lastUsedAt()), t.revokedAt() != null))
                .toList();
        String base = publicUrl == null || publicUrl.isBlank()
                ? request.getScheme() + "://" + request.getServerName()
                        + (request.getServerPort() == 80 || request.getServerPort() == 443 ? "" : ":" + request.getServerPort())
                : publicUrl.replaceAll("/+$", "");
        model.addAttribute("csrf", AdminGuard.csrfToken(request.getSession()));
        model.addAttribute("tenantName", tenants.name(admin.tenantId()));
        model.addAttribute("tokens", rows);
        model.addAttribute("endpoint", base + "/mcp");
        return "agents";
    }

    @PostMapping(PAGE + "/create")
    public RedirectView create(AdminPrincipal admin, @RequestParam(name = "name", defaultValue = "") String name,
            RedirectAttributes flash) {
        String clean = name.strip();
        if (clean.isEmpty() || clean.length() > MAX_NAME) {
            flash.addFlashAttribute("error", "Give the token a name of up to " + MAX_NAME + " characters, such as Zer0.");
            return to();
        }
        McpTokens.Created created = tokens.create(admin.tenantId(), clean, admin.displayName());
        flash.addFlashAttribute("secret", created.secret());
        flash.addFlashAttribute("notice", "Token created. Copy it now: it is not shown again.");
        return to();
    }

    @PostMapping(PAGE + "/revoke")
    public RedirectView revoke(AdminPrincipal admin, @RequestParam("id") long id, RedirectAttributes flash) {
        flash.addFlashAttribute(tokens.revoke(admin.tenantId(), id) ? "notice" : "error",
                tokens.list(admin.tenantId()).stream().anyMatch(t -> t.id() == id)
                        ? "Token revoked. Anything using it stops working now." : "No such token.");
        return to();
    }

    private static RedirectView to() {
        RedirectView view = new RedirectView(PAGE, true);
        view.setExpandUriTemplateVariables(false);
        view.setExposeModelAttributes(false);
        return view;
    }
}
