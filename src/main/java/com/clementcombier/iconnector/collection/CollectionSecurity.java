package com.clementcombier.iconnector.collection;

import java.io.IOException;
import java.sql.SQLException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Uses database accounts and directs an empty installation to setup.
 */
@Configuration
@EnableConfigurationProperties(CollectionSettings.class)
public class CollectionSecurity {

    @Bean
    PasswordEncoder collectionPasswordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    @Bean
    UserDetailsService collectionUsers(
            CollectionSettings settings,
            ObjectProvider<OrganisationRegistry> organisations
    ) {
        return username -> {
            if (!settings.enabled()) {
                throw new UsernameNotFoundException(
                        "Data collection is disabled."
                );
            }

            return organisations.getObject().loadUser(username);
        };
    }

    @Bean
    SecurityFilterChain collectionSecurityFilter(
            HttpSecurity http,
            CollectionSettings settings,
            Environment environment,
            ObjectProvider<OrganisationRegistry> organisations
    ) throws Exception {
        if (!settings.enabled()) {
            return http
                    .authorizeHttpRequests(auth -> auth
                            .requestMatchers(
                                    "/collection/**",
                                    "/api/collection/**",
                                    "/setup/**",
                                    "/api/installation/**",
                                    "/api/installation",
                                    "/admin/**",
                                    "/api/admin/**"
                            ).denyAll()
                            .anyRequest().permitAll()
                    )
                    .csrf(csrf -> csrf.disable())
                    .build();
        }

        if (!environment.matchesProfiles("postgres")) {
            throw new IllegalStateException(
                    "Enable the postgres profile before enabling data collection."
            );
        }

        var registry = organisations.getObject();

        http.addFilterBefore(
                new OncePerRequestFilter() {
                    @Override
                    protected void doFilterInternal(
                            HttpServletRequest request,
                            HttpServletResponse response,
                            FilterChain chain
                    ) throws ServletException, IOException {
                        String path = request.getRequestURI()
                                .substring(request.getContextPath().length());

                        try {
                            if (request.getMethod().equals("GET")
                                    && path.equals("/login")
                                    && !registry.configured()) {
                                response.sendRedirect(
                                        request.getContextPath()
                                                + "/setup/index.html"
                                );
                                return;
                            }
                        } catch (SQLException error) {
                            throw new ServletException(
                                    "Unable to read installation state.",
                                    error
                            );
                        }

                        chain.doFilter(request, response);
                    }
                },
                UsernamePasswordAuthenticationFilter.class
        );

        return http
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                "/login",
                                "/error",
                                "/api/health",
                                "/setup/**",
                                "/collection/styles.css",
                                "/api/installation",
                                "/api/installation/setup"
                        ).permitAll()
                        .requestMatchers(
                                "/collection/**",
                                "/api/collection/**"
                        ).hasRole("DESIGNER")
                        .anyRequest().hasRole("ADMIN")
                )
                .formLogin(form -> form.successHandler(
                        (request, response, authentication) -> {
                            boolean administrator =
                                    authentication.getAuthorities().stream()
                                            .anyMatch(role ->
                                                    role.getAuthority()
                                                            .equals("ROLE_ADMIN")
                                            );

                            String destination = administrator
                                    ? "/admin/index.html"
                                    : "/collection/index.html";

                            response.sendRedirect(
                                    request.getContextPath() + destination
                            );
                        }
                ))
                .httpBasic(Customizer.withDefaults())
                .exceptionHandling(errors ->
                        errors.defaultAuthenticationEntryPointFor(
                                new HttpStatusEntryPoint(
                                        HttpStatus.UNAUTHORIZED
                                ),
                                request ->
                                        request.getRequestURI().startsWith(
                                                request.getContextPath()
                                                        + "/api/"
                                        )
                        )
                )
                .build();
    }
}