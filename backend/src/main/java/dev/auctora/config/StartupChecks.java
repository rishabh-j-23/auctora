package dev.auctora.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.util.Arrays;

/**
 * Fails fast on obviously unsafe production configuration ({@code prod} profile or
 * {@code AUCTORA_REQUIRE_SECRETS=true}) and prints loud warnings when the development defaults
 * are in use.
 */
@Component
public class StartupChecks implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(StartupChecks.class);

    private final AppProperties properties;
    private final Environment environment;

    public StartupChecks(AppProperties properties, Environment environment) {
        this.properties = properties;
        this.environment = environment;
    }

    @Override
    public void run(ApplicationArguments args) {
        boolean prodProfile = Arrays.stream(environment.getActiveProfiles())
                .anyMatch(p -> p.equalsIgnoreCase("prod"));
        boolean enforce = prodProfile || "true".equalsIgnoreCase(environment.getProperty("AUCTORA_REQUIRE_SECRETS", "false"));

        String jwt = properties.getJwtSecret() == null ? "" : properties.getJwtSecret();
        String master = properties.getMasterKey() == null ? "" : properties.getMasterKey();
        boolean weakJwt = jwt.contains("change-me") || jwt.length() < 32;
        boolean weakMaster = master.contains("change-me") || master.length() < 24;

        if (weakJwt || weakMaster) {
            String message = "Auctora is using " + (prodProfile ? "missing or weak production secrets" : "development secrets")
                    + " for "
                    + (weakJwt ? "AUCTORA_JWT_SECRET " : "")
                    + (weakMaster ? "AUCTORA_MASTER_KEY " : "")
                    + "— set strong random values (e.g. `openssl rand -base64 48`) before exposing this server.";
            if (enforce) {
                throw new IllegalStateException(message);
            }
            log.warn("********************************************************************************");
            log.warn("{}", message);
            log.warn("********************************************************************************");
        }

        String exportUrl = properties.getAuditExport().getUrl();
        if (exportUrl != null && !exportUrl.isBlank()) {
            boolean https = exportUrl.startsWith("https://");
            boolean loopback = exportUrl.startsWith("http://localhost:")
                    || exportUrl.startsWith("http://127.0.0.1:");
            if (!https && !loopback) {
                String message = "AUCTORA_AUDIT_EXPORT_URL must use HTTPS (loopback HTTP allowed for local testing): "
                        + exportUrl;
                if (enforce) {
                    throw new IllegalStateException(message);
                }
                log.warn("{}", message);
            }
        }

        String[] active = environment.getActiveProfiles();
        String[] defaults = environment.getDefaultProfiles();
        String profiles = active.length == 0
                ? (defaults.length == 0 ? "none" : String.join(",", defaults) + " (default)")
                : String.join(",", active);
        String port = environment.getProperty("server.port", "8080");

        boolean dashboardBundled = new ClassPathResource("static/index.html").exists();
        if (dashboardBundled) {
            log.info("Auctora started (profiles: {}). Dashboard: http://localhost:{}", profiles, port);
        } else if (prodProfile) {
            log.warn("Auctora started (profiles: {}) WITHOUT a bundled dashboard: /index.html is missing from the jar. "
                    + "Build the frontend and re-run `mvn package` to serve the UI from Spring Boot.", profiles);
        } else {
            log.info("Auctora started (profiles: {}) without a bundled dashboard: API and gateway only. "
                    + "Use `npm run dev` at http://localhost:5173 for the UI, or build the frontend to bundle it.", profiles);
        }
    }
}
