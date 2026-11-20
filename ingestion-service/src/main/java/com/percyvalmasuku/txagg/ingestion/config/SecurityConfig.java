package com.percyvalmasuku.txagg.ingestion.config;

import com.percyvalmasuku.txagg.ingestion.adapter.in.rest.CurrentCustomer;
import com.percyvalmasuku.txagg.ingestion.adapter.in.rest.ProblemCode;
import com.percyvalmasuku.txagg.ingestion.adapter.in.rest.Problems;
import jakarta.servlet.DispatcherType;
import java.util.function.Supplier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.firewall.RequestRejectedHandler;

/**
 * {@code ingestion-service} as an OAuth2 resource server (AD-10), the same as {@code query-api}: a copy,
 * since services share no code (AD-1). The decoder is Spring Boot's, from
 * {@code spring.security.oauth2.resourceserver.jwt.*}: keys from {@code jwk-set-uri}, issuer and
 * audience {@code txagg-api} checked. Every path needs a valid token with a {@code customer_id}
 * claim holding a UUID, except the probes, the API description and Swagger UI.
 *
 * <p>Refusals are problem bodies: {@code 401 unauthenticated} from the entry point, {@code 403
 * forbidden} from the access-denied handler, set on both the exception handling and the resource
 * server so a bad token and a missing one answer alike. A key set out of reach is {@code 503
 * service-unavailable}.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class SecurityConfig {

    static final String[] PUBLIC_PATHS = {
        "/actuator/health/liveness",
        "/actuator/health/readiness",
        "/v3/api-docs/**",
        "/swagger-ui.html",
        "/swagger-ui/**"
    };

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http) {
        AuthenticationEntryPoint entryPoint = (request, response, failure) -> {
            // No error description: it could repeat what the caller sent.
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            Problems.write(response, ProblemCode.UNAUTHENTICATED);
        };
        // The key set out of reach (Keycloak down or starting) is an outage, not a bad token.
        AuthenticationFailureHandler failureHandler = (request, response, failure) -> {
            if (failure instanceof AuthenticationServiceException) {
                Problems.write(response, ProblemCode.SERVICE_UNAVAILABLE);
            } else {
                entryPoint.commence(request, response, failure);
            }
        };
        AccessDeniedHandler deniedHandler =
                (request, response, failure) -> Problems.write(response, ProblemCode.FORBIDDEN);
        // CSRF rides on credentials a browser attaches by itself (cookies, a session). This API keeps
        // no session and reads only a bearer token the caller sets on each request, so there is
        // nothing for a forged cross-site request to borrow.
        http.csrf(AbstractHttpConfigurer::disable) // NOSONAR java:S4502 stateless bearer-token API
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(authorize -> authorize
                        // The error path renders a problem for a status already decided.
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(PUBLIC_PATHS).permitAll()
                        .anyRequest().access(SecurityConfig::customerToken))
                .oauth2ResourceServer(resourceServer -> resourceServer
                        .jwt(jwt -> {})
                        .authenticationEntryPoint(entryPoint)
                        .accessDeniedHandler(deniedHandler)
                        .withObjectPostProcessor(new ObjectPostProcessor<BearerTokenAuthenticationFilter>() {
                            @Override
                            public <O extends BearerTokenAuthenticationFilter> O postProcess(O filter) {
                                filter.setAuthenticationFailureHandler(failureHandler);
                                return filter;
                            }
                        }))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(entryPoint)
                        .accessDeniedHandler(deniedHandler));
        return http.build();
    }

    /** A request the firewall refuses (encoded slashes, {@code ..} and the like) is a bad request. */
    @Bean
    RequestRejectedHandler requestRejectedHandler() {
        return (request, response, rejected) -> Problems.write(response, ProblemCode.BAD_REQUEST);
    }

    /**
     * Granted for a token carrying a {@code customer_id} UUID. Without a token Spring Security
     * answers 401 through the entry point; with a token lacking the claim, 403.
     */
    static AuthorizationResult customerToken(
            Supplier<? extends Authentication> authentication, RequestAuthorizationContext context) {
        return new AuthorizationDecision(authentication.get() instanceof JwtAuthenticationToken token
                && CurrentCustomer.from(token.getToken()).isPresent());
    }
}
