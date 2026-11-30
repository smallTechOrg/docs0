package com.docs0.web.admin;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/** /admin on its own opens the Sources page instead of a 404. */
@Controller
public class AdminHomeController {

    @GetMapping({"/admin", "/admin/"})
    public String home() {
        return "redirect:/admin/sources";
    }
}
