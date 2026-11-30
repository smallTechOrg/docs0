package com.tools0.web.admin;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/** /admin on its own opens the Sources page instead of a 404. */
@Controller
public class AdminHomeController {

    @GetMapping({"/admin", "/admin/"})
    public String home(AdminPrincipal admin) {
        // Signed in (the guard runs first); every admin page starts from Sources.
        return "redirect:/admin/sources";
    }
}
