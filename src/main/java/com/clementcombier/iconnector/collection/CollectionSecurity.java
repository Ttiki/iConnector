package com.clementcombier.iconnector.collection;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;

/** Authenticates collection users and restricts existing administration APIs. */
@Configuration
@EnableConfigurationProperties(CollectionSettings.class)
public class CollectionSecurity {

    @Bean
    UserDetailsService collectionUsers(CollectionSettings settings) {
        var users = new InMemoryUserDetailsManager();

        if (settings.enabled()) {
            var encoder =
                    PasswordEncoderFactories.createDelegatingPasswordEncoder();

            for (var account : settings.accounts()) {
                String[] roles = account.administrator()
                        ? new String[]{"DESIGNER", "ADMIN"}
                        : new String[]{"DESIGNER"};

                users.createUser(
                        User.withUsername(account.username())
                                .password(encoder.encode(account.password()))
                                .roles(roles)
                                .build()
                );
            }
        }

        return users;
    }

    @Bean
    SecurityFilterChain collectionSecurityFilter(
            HttpSecurity http,
            CollectionSettings settings,
            Environment environment
    ) throws Exception {
        if (!settings.enabled()) {
            return http
                    .authorizeHttpRequests(auth -> auth
                            .requestMatchers(
                                    "/collection/**",
                                    "/api/collection/**"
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

        return http
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                "/login",
                                "/error",
                                "/api/health"
                        ).permitAll()
                        .requestMatchers(
                                "/collection/**",
                                "/api/collection/**"
                        ).hasRole("DESIGNER")
                        .anyRequest().hasRole("ADMIN")
                )
                .formLogin(form -> form.defaultSuccessUrl(
                        "/collection/index.html",
                        true
                ))
                .httpBasic(Customizer.withDefaults())
                .exceptionHandling(errors ->
                        errors.defaultAuthenticationEntryPointFor(
                                new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED),
                                request -> request.getRequestURI().startsWith(
                                        request.getContextPath() + "/api/"
                                )
                        )
                )
                .build();
    }
}