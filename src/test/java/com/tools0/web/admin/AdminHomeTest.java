package com.tools0.web.admin;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

class AdminHomeTest extends com.tools0.Phase6IntegrationTest {

    @Autowired
    MockMvc mvc;

    @Test
    void adminOnItsOwnOpensTheSourcesPage() throws Exception {
        mvc.perform(get("/admin")).andExpect(redirectedUrl("/admin/sources"));
    }
}
