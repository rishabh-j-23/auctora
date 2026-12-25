package dev.auctora.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.auctora.service.JwtService;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.convert.converter.Converter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Stateless JWT security built on Spring Security's OAuth2 Resource Server. Three ordered chains:
 *
 * <ol>
 *   <li>{@code /gateway/**} — agent tokens only ({@code typ=agent}); validated with NimbusJwtDecoder,
 *       then {@code ActionService} adds the DB-backed revocation / agent-status checks.</li>
 *   <li>{@code /api/**} — human sessions ({@code typ=human}); signup, login and token exchange are
 *       public; every other endpoint requires a bearer JWT. The JWT principal is converted to
 *       {@link AuthUser} so controllers can keep using {@code @AuthenticationPrincipal AuthUser}.</li>
 *   <li>Everything else — the bundled SPA, static assets and actuator health — is public.</li>
 * </ol>
 *
 * Both decoders use HS256 with the key derived from {@code AUCTORA_JWT_SECRET} and enforce issuer,
 * timestamps and the token-type claim, so an agent token can never authenticate a human API call
 * (or vice versa).
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {
    private final AppProperties properties;
    private final ObjectMapper objectMapper;

    public SecurityConfig(AppProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    @Order(1)
    public SecurityFilterChain gatewaySecurityFilterChain(HttpSecurity http, JwtService jwtService,
                                                           DpopVerificationFilter dpopFilter) throws Exception {
        http
                .securityMatcher("/gateway/**")
                .csrf(AbstractHttpConfigurer::disable)
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .addFilterAfter(dpopFilter, BearerTokenAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.OPTIONS, "/gateway/**").permitAll()
                        // GET /gateway/mcp answers 405 Method Not Allowed and needs no token.
                        .requestMatchers(HttpMethod.GET, "/gateway/mcp").permitAll()
                        .anyRequest().hasAuthority("ROLE_AGENT"))
                .oauth2ResourceServer(oauth2 -> oauth2
                        .bearerTokenResolver(new DefaultBearerTokenResolver())
                        .authenticationEntryPoint(gatewayEntryPoint())
                        .jwt(jwt -> jwt
                                .decoder(jwtDecoder(jwtService, JwtService.TYPE_AGENT, "agent"))
                                .jwtAuthenticationConverter(agentAuthenticationConverter())));
        return http.build();
    }

    @Bean
    @Order(2)
    public SecurityFilterChain apiSecurityFilterChain(HttpSecurity http, JwtService jwtService) throws Exception {
        http
                .securityMatcher("/api/**")
                .csrf(AbstractHttpConfigurer::disable)
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.OPTIONS, "/api/**").permitAll()
                        .requestMatchers("/api/auth/**", "/api/v1/**", "/api/public/**", "/api/oauth/callback").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2
                        .bearerTokenResolver(publicEndpointAwareBearerTokenResolver())
                        .authenticationEntryPoint(apiEntryPoint())
                        .jwt(jwt -> jwt
                                .decoder(jwtDecoder(jwtService, JwtService.TYPE_HUMAN, "human"))
                                .jwtAuthenticationConverter(humanAuthenticationConverter())));
        return http.build();
    }

    @Bean
    @Order(3)
    public SecurityFilterChain webSecurityFilterChain(HttpSecurity http,
                                                       ClientRegistrationRepository registrations,
                                                       dev.auctora.service.OidcLoginService oidcLogin,
                                                       dev.auctora.service.OidcSettingsService oidcSettings) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                // OIDC is dynamically enabled/disabled by the OWNER in Settings (no restart).
                .oauth2Login(oauth2 -> oauth2
                        .loginPage("/login") // keep the bundled SPA login page, disable Spring's default OAuth2 login form
                        .clientRegistrationRepository(registrations)
                        .authorizationEndpoint(a -> a.baseUri("/oauth2/authorization"))
                        .redirectionEndpoint(r -> r.baseUri("/login/oauth2/code/*"))
                        .successHandler((request, response, authentication) -> {
                            if (!oidcSettings.get().settings().enabled()) {
                                response.sendRedirect("/login?oidc=disabled");
                                return;
                            }
                            String code = oidcLogin.complete((OidcUser) authentication.getPrincipal());
                            response.sendRedirect("/login?oidc="
                                    + java.net.URLEncoder.encode(code, StandardCharsets.UTF_8));
                        }));
        return http.build();
    }

    /**
     * Public API endpoints never try to authenticate: a stale or malformed {@code Authorization}
     * header left over in a client must not turn login, signup or agent token exchange into a 401.
     */
    private BearerTokenResolver publicEndpointAwareBearerTokenResolver() {
        DefaultBearerTokenResolver delegate = new DefaultBearerTokenResolver();
        return request -> {
            String path = request.getRequestURI();
            if (path.startsWith("/api/auth/") || path.startsWith("/api/v1/")
                    || path.startsWith("/api/public/") || path.startsWith("/api/oauth/callback")) {
                return null;
            }
            return delegate.resolve(request);
        };
    }

    private JwtDecoder jwtDecoder(JwtService jwtService, String expectedType, String label) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(jwtService.signingKey())
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
        OAuth2TokenValidator<Jwt> typeValidator = jwt -> {
            if (!expectedType.equals(jwt.getClaimAsString("typ"))) {
                return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token",
                        "A " + label + " token is required on this endpoint.", null));
            }
            if (jwt.getSubject() == null || jwt.getSubject().isBlank()) {
                return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token",
                        "Token is missing its subject.", null));
            }
            return OAuth2TokenValidatorResult.success();
        };
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(JwtService.ISSUER), typeValidator));
        return decoder;
    }

    private Converter<Jwt, ? extends AbstractAuthenticationToken> humanAuthenticationConverter() {
        return jwt -> {
            AuthUser user = new AuthUser(jwt.getSubject(), jwt.getClaimAsString("email"), jwt.getClaimAsString("name"));
            return new UsernamePasswordAuthenticationToken(user, null, List.of(new SimpleGrantedAuthority("ROLE_HUMAN")));
        };
    }

    private Converter<Jwt, ? extends AbstractAuthenticationToken> agentAuthenticationConverter() {
        return jwt -> new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_AGENT")));
    }

    private AuthenticationEntryPoint apiEntryPoint() {
        return (request, response, authException) ->
                writeJson(response, HttpServletResponse.SC_UNAUTHORIZED, "unauthorized", "Sign in to continue.");
    }

    /**
     * Keeps the gateway's structured error codes ({@code missing_token}, {@code invalid_token},
     * {@code token_expired}) for JWT failures caught by the resource-server filter. Revocation and
     * disabled-agent failures ({@code token_revoked}) are raised later by {@code ActionService}.
     */
    private AuthenticationEntryPoint gatewayEntryPoint() {
        return (request, response, authException) -> {
            org.slf4j.LoggerFactory.getLogger(SecurityConfig.class)
                    .debug("Gateway authentication failed", authException);
            String error;
            String message;
            if (authException instanceof OAuth2AuthenticationException oauth) {
                OAuth2Error oauthError = oauth.getError();
                String description = oauthError.getDescription() == null ? "" : oauthError.getDescription();
                String detail = (description + " " + (authException.getMessage() == null ? "" : authException.getMessage()))
                        .toLowerCase(Locale.ROOT);
                if (detail.contains("expired")) {
                    error = "token_expired";
                    message = "Token has expired.";
                } else {
                    error = "invalid_token";
                    message = "Token is malformed or invalid.";
                }
            } else {
                error = "missing_token";
                message = "An agent bearer token is required.";
            }
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer realm=\"auctora\"");
            Map<String, Object> body = new LinkedHashMap<>();
            if ("/gateway/mcp".equals(request.getRequestURI())) {
                // Keep MCP auth failures in the JSON-RPC error envelope used by McpController.
                Map<String, Object> rpcError = new LinkedHashMap<>();
                rpcError.put("code", -32001);
                rpcError.put("message", message);
                body.put("jsonrpc", "2.0");
                body.put("id", null);
                body.put("error", rpcError);
            } else {
                body.put("error", error);
                body.put("message", message);
            }
            writeJson(response, HttpServletResponse.SC_UNAUTHORIZED, body);
        };
    }

    private void writeJson(HttpServletResponse response, int status, String error, String message) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", error);
        body.put("message", message);
        writeJson(response, status, body);
    }

    private void writeJson(HttpServletResponse response, int status, Map<String, Object> body) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(objectMapper.writeValueAsString(body));
    }

    /** DPoP verification runs only inside the gateway security chain, not as a global servlet filter. */
    @Bean
    public FilterRegistrationBean<DpopVerificationFilter> dpopFilterRegistration(DpopVerificationFilter filter) {
        FilterRegistrationBean<DpopVerificationFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        List<String> origins = new ArrayList<>();
        String configured = properties.getFrontendOrigin();
        if (configured != null && !configured.isBlank()) {
            origins.add(configured.trim().replaceAll("/+$", ""));
        }
        // Only the dev profile allows the Vite dev server origins; prod is same-origin unless
        // AUCTORA_FRONTEND_ORIGIN (or auctora.frontend-origin) explicitly names one origin.
        if (properties.isDevCors()) {
            origins.add("http://localhost:5173");
            origins.add("http://127.0.0.1:5173");
        }
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(origins.stream().distinct().toList());
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type", "Accept"));
        config.setExposedHeaders(List.of("Content-Disposition"));
        config.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }
}
