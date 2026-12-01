package com.tools0.isolation;

import static org.assertj.core.api.Assertions.assertThat;

import com.tools0.tenant.TenantService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The only place the single configured tenant may be assumed is the compatibility layer
 * ({@code com.tools0.tenant.local}) and the entry points that serve the pilot by design. Everything else is told
 * which tenant it works for.
 */
class CompatLayerTest {

    private static final Path MAIN = Path.of("src/main/java");
    private static final String LOCAL_PACKAGE = "com/tools0/tenant/local/";
    /** Entry points that serve the configured local tenant by design. */
    private static final List<String> PILOT_ENTRY_POINTS = List.of(
            "com/tools0/slack/SlackGateway.java",     // Socket Mode serves the one configured Slack app
            "com/tools0/job/JobTasks.java",           // the jobs register the one configured Slack workspace, no listener
            "com/tools0/web/StatusController.java");  // the public status page and /health report the local tenant

    private static List<Path> mainSources() throws IOException {
        try (Stream<Path> files = Files.walk(MAIN)) {
            return files.filter(p -> p.toString().endsWith(".java")).toList();
        }
    }

    private static String relative(Path file) {
        return MAIN.relativize(file).toString().replace('\\', '/');
    }

    @Test
    void noCodeAssumesAGlobalCurrentTenant() throws IOException {
        for (Path file : mainSources()) {
            String text = Files.readString(file);
            assertThat(text).as(relative(file)).doesNotContainPattern("\\.current\\(\\)")
                    .doesNotContainPattern("Tenant\\s+current\\(");
        }
        assertThat(TenantService.class.getDeclaredMethods()).extracting(m -> m.getName()).doesNotContain("current",
                "reset");
    }

    @Test
    void theLocalTenantCompatLayerIsUsedOnlyByThePilotEntryPoints() throws IOException {
        for (Path file : mainSources()) {
            String name = relative(file);
            if (name.startsWith(LOCAL_PACKAGE) || PILOT_ENTRY_POINTS.contains(name)) {
                continue;
            }
            assertThat(Files.readString(file)).as(name).doesNotContain("com.tools0.tenant.local")
                    .doesNotContain("LocalTenantResolver");
        }
    }

    @Test
    void theConfiguredSlackTokenIsReadOnlyByThePilot() throws IOException {
        for (Path file : mainSources()) {
            String name = relative(file);
            if (name.startsWith(LOCAL_PACKAGE) || PILOT_ENTRY_POINTS.contains(name) || name.equals(
                    "com/tools0/config/Tools0Properties.java")) {
                continue;
            }
            assertThat(Files.readString(file)).as(name).doesNotContain("botToken()");
        }
    }

    @Test
    void everyTenantScopedControllerGetsItsTenantFromThePrincipal() throws IOException {
        List<String> controllers;
        try (Stream<Path> files = Files.walk(MAIN.resolve("com/tools0/web/admin"))) {
            controllers = files.filter(p -> p.getFileName().toString().endsWith("Controller.java"))
                    .map(p -> p.getFileName().toString()).collect(Collectors.toList());
        }
        assertThat(controllers).isNotEmpty();
        for (String controller : controllers) {
            String text = Files.readString(MAIN.resolve("com/tools0/web/admin/" + controller));
            assertThat(text).as(controller).doesNotContain("TenantService.current").contains("AdminPrincipal admin");
        }
    }

    @Test
    void thereIsNoSignInButZer0() {
        for (String gone : List.of("com/tools0/tenant/local/LocalAdminAuthenticator.java",
                "com/tools0/web/admin/SlackAdminAuthenticator.java", "com/tools0/web/admin/AdminAuthenticator.java",
                "com/tools0/web/slack/AdminLoginController.java", "com/tools0/slack/HttpSlackSignIn.java")) {
            assertThat(MAIN.resolve(gone)).as(gone).doesNotExist();
        }
    }
}
