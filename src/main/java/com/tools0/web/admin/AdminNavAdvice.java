package com.tools0.web.admin;

import com.tools0.config.Tools0Properties;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/**
 * Every admin page shows a Sign out button; in multi-tenant mode also the Start link.
 */
@ControllerAdvice(basePackageClasses = AdminNavAdvice.class)
public class AdminNavAdvice {

    private final Tools0Properties props;

    public AdminNavAdvice(Tools0Properties props) {
        this.props = props;
    }

    @ModelAttribute
    public void nav(Model model, HttpServletRequest request) {
        if (props.multiTenant()) {
            model.addAttribute("multiTenant", true);
        }
        model.addAttribute("signOut", true);
        model.addAttribute("navCsrf", AdminGuard.csrfToken(request.getSession()));
    }
}
