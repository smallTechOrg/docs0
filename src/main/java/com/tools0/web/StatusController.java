package com.tools0.web;

import com.tools0.config.Tools0Properties;
import com.tools0.tenant.local.LocalTenantResolver;
import com.tools0.web.StatusContributor.ComponentStatus;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;

@Controller
public class StatusController {

    private final StatusService status;
    private final LocalTenantResolver local;
    private final Tools0Properties props;
    private final com.tools0.zer0.Zer0Properties zer0;

    /**
     * The public status page and /health report the configured local tenant only, never any other tenant. In
     * multi-tenant mode there is no single tenant to show: / is the landing page and /health says only UP.
     */
    public StatusController(StatusService status, LocalTenantResolver local, Tools0Properties props,
            com.tools0.zer0.Zer0Properties zer0) {
        this.status = status;
        this.local = local;
        this.props = props;
        this.zer0 = zer0;
    }

    @GetMapping("/")
    public String page(Model model) {
        if (props.multiTenant()) {
            return "landing";
        }
        model.addAttribute("s", status.snapshot(local.tenant().id()));
        return "status";
    }

    /**
     * UP whenever the app and database respond; integrations report their own state underneath. With
     * TOOLS0_ADMIN_PASSWORD set (hosted) the endpoint is open to the world, so it says only UP.
     */
    @GetMapping("/health")
    @ResponseBody
    public Map<String, Object> health() {
        if (props.multiTenant() || props.adminPasswordSet() || zer0.webSignIn()) {
            return Map.of("status", "UP");
        }
        var snap = status.snapshot(local.tenant().id());
        Map<String, Object> components = new LinkedHashMap<>();
        for (ComponentStatus c : snap.components()) {
            components.put(c.name(), Map.of("state", c.state().name(), "detail", c.detail() == null ? "" : c.detail()));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "UP");
        body.put("tenant", snap.tenantName());
        body.put("documents", snap.documents());
        body.put("questions", snap.questions());
        body.put("components", components);
        return body;
    }
}
