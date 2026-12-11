package com.omnipay.app;

import com.omnipay.identity.Merchants;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;

/** The one place that says who may call what. Anything not listed is refused. */
@Configuration
@ConditionalOnWebApplication
@EnableWebSecurity
class SecurityConfig {

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http, Merchants merchants,
                                    @Value("${omnipay.admin.token:}") String adminToken) throws Exception {
        return http
                // CSRF attacks rely on browsers sending cookies automatically. We use no cookies.
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(rules -> rules
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        // Providers have no API key; their signature is checked instead.
                        .requestMatchers(HttpMethod.POST, "/v1/webhooks/*").permitAll()
                        .requestMatchers("/v1/admin/**").hasRole("ADMIN")
                        .requestMatchers("/v1/**").hasRole("MERCHANT")
                        .anyRequest().denyAll())
                .addFilterBefore(new ApiKeyAuthenticationFilter(merchants, adminToken), AuthorizationFilter.class)
                .exceptionHandling(errors -> errors
                        // One answer for missing, wrong and revoked keys, so nothing can be learned from it.
                        .authenticationEntryPoint((request, response, e) ->
                                problem(response, 401, "Unauthorized"))
                        .accessDeniedHandler((request, response, e) -> problem(response, 403, "Forbidden")))
                .build();
    }

    private static void problem(HttpServletResponse response, int status, String title) throws IOException {
        response.setStatus(status);
        if (status == 401) {
            response.setHeader("WWW-Authenticate", "Bearer");
        }
        response.setContentType("application/problem+json");
        response.getWriter().write("{\"status\":" + status + ",\"title\":\"" + title + "\"}");
    }
}
