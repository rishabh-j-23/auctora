package dev.auctora.web;

import dev.auctora.service.DpopService;
import dev.auctora.service.TokenService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/tokens")
public class TokenController {
    private final TokenService tokenService;
    private final DpopService dpop;

    public TokenController(TokenService tokenService, DpopService dpop) {
        this.tokenService = tokenService;
        this.dpop = dpop;
    }

    @PostMapping
    public TokenService.TokenResponse exchange(@RequestBody TokenRequest request, HttpServletRequest http) {
        String jkt = dpop.verify(http.getHeader("DPoP"), http.getMethod(), http.getRequestURL().toString(), null);
        return tokenService.exchange(request.clientId(), request.clientSecret(), request.intent(), jkt);
    }

    public record TokenRequest(String clientId, String clientSecret, String intent) {
    }
}
