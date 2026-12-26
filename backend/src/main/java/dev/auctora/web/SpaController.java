package dev.auctora.web;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Serves the single-page dashboard for client-side routes when the UI is bundled into the jar.
 * API, gateway and actuator paths are handled by their own controllers before reaching this mapping.
 */
@Controller
public class SpaController {
    @GetMapping({"/", "/login", "/playground", "/approvals", "/agents", "/tools", "/credentials", "/policy", "/team", "/audit", "/settings", "/docs"})
    public String index() {
        return "forward:/index.html";
    }
}
