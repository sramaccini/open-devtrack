/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.platform;

import com.logicwarez.authz.bff.BffConfigurer;
import com.logicwarez.authz.bff.BffControllers;
import com.logicwarez.authz.rbac.RbacAdminSecurity;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.security.web.header.writers.StaticHeadersWriter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

/**
 * One filter chain for the whole monolith: the BFF of authz-library (login, session, CSRF, Origin check), its RBAC
 * administration API, and every other path signed in.
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    /** The webhooks of the code hosts (ADR-35), under /api so that the proxy of the runtime forwards them. */
    public static final String DEVELOPMENT_HOOKS = "/api/hooks/development/*";

    @Bean
    SecurityFilterChain security(HttpSecurity http, MeterRegistry metrics,
                                 @Value("${management.server.port:-1}") int managementPort) throws Exception {
        http.with(BffConfigurer.bff(), Customizer.withDefaults())
            .authorizeHttpRequests(auth -> RbacAdminSecurity.adminApi(auth
                    .requestMatchers(BffControllers.PUBLIC_PATHS).permitAll()
                    .requestMatchers("/actuator/health/**", "/actuator/info").permitAll()
                    // The webhooks of the code hosts (ADR-35): no session, each checked by the signature of its
                    // connection in the controller
                    .requestMatchers(HttpMethod.POST, DEVELOPMENT_HOOKS).permitAll()
                    // The metrics only on the management port of the installation, never through the proxy (ADR-24)
                    .requestMatchers(request -> managementPort > 0 && request.getLocalPort() == managementPort
                            && "/actuator/prometheus".equals(request.getRequestURI())).permitAll())
                .anyRequest().authenticated())
            // The answers of the back end are data, never pages (ADR-23): nothing may load from them or frame them.
            // nosniff, no-store and X-Frame-Options are the defaults of Spring Security, HSTS too on the requests
            // that arrive over TLS (X-Forwarded-Proto from the proxy, server.forward-headers-strategy).
            // Content-Disposition: attachment on every answer that has none (ASVS 14.4.2): a browser that opens an
            // answer saves it instead of drawing it. The attachments keep their own, with the name of the file.
            .headers(headers -> headers
                .contentSecurityPolicy(csp -> csp.policyDirectives("default-src 'none'; frame-ancestors 'none'"))
                .referrerPolicy(referrer -> referrer.policy(ReferrerPolicy.NO_REFERRER))
                .httpStrictTransportSecurity(hsts -> hsts.includeSubDomains(true).maxAgeInSeconds(31_536_000))
                .addHeaderWriter(new StaticHeadersWriter("Content-Disposition", "attachment")))
            // A log line for each refusal (ASVS 7.2.2), with the user and the tenant of the session just loaded
            .addFilterAfter(new AccessRefusalLog(metrics), SecurityContextHolderFilter.class)
            // A code host signs its webhook with the secret of the connection; it has no session, so no CSRF token
            .csrf(csrf -> csrf.ignoringRequestMatchers(
                PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, DEVELOPMENT_HOOKS)));
        return http.build();
    }
}
