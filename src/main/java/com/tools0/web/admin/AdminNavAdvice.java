package com.tools0.web.admin;

import com.tools0.config.Tools0Properties;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/**
 * In multi-tenant mode every admin page shows the Start link; with a session sign-in (Slack or Zer0) a Sign out
 * button. Nothing is added otherwise.
 */
@ControllerAdvice(basePackageClasses = AdminNavAdvice.class)
public class AdminNavAdvice {

    private final Tools0Properties props;
    private final com.tools0.zer0.Zer0Properties zer0;

    public AdminNavAdvice(Tools0Properties props, com.tools0.zer0.Zer0Properties zer0) {
        this.props = props;
        this.zer0 = zer0;
    }

    @ModelAttribute
    public void nav(Model model, HttpServletRequest request) {
        if (props.multiTenant()) {
            model.addAttribute("multiTenant", true);
        }
        if (props.multiTenant() || zer0.webSignIn()) {
            model.addAttribute("signOut", true);
            model.addAttribute("navCsrf", AdminGuard.csrfToken(request.getSession()));
        }
    }
}
