package co.istad.restfulemployeeapi.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.AbstractSecurityBuilder;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

import java.util.Collection;
import java.util.List;
import java.util.Map;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    public PasswordEncoder encoder() {
        return new BCryptPasswordEncoder();
    }

//    @Bean
//    public InMemoryUserDetailsManager userDetailsManager() {
//
//        UserDetails admin = User.builder()
//                .username("admin")
//                .password(encoder().encode("admin123"))
//                .roles("ADMIN", "USER")
//                .build();
//
//        UserDetails user1 = User.builder()
//                .username("user1")
//                .password(encoder().encode("user123"))
//                .roles("USER")
//                .build();
//
//        InMemoryUserDetailsManager userDetailsManager = new InMemoryUserDetailsManager();
//        userDetailsManager.createUser(admin);
//        userDetailsManager.createUser(user1);
//
//        return userDetailsManager;
//
//    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) {

        // Disable CSRF
        http.csrf(AbstractHttpConfigurer::disable);

        // REST constraint
        http.sessionManagement(
                session ->
                        session.sessionCreationPolicy(
                                SessionCreationPolicy.STATELESS
                        )
        );

        //
        http.authorizeHttpRequests(
                request ->
                        request
                                .requestMatchers(
                                        "/swagger-ui/index.html/**",
                                        "/swagger-ui/**",
                                        "/v3/api-docs/**").permitAll()
                                .requestMatchers(HttpMethod.DELETE,"/api/v1/employees/**").hasRole("ADMIN")
                                .requestMatchers("/api/v1/employees/**").hasAnyRole("EMPLOYEE", "MANAGER", "ADMIN")
                                .anyRequest()
                                .authenticated()
        );

        // Security Mechanism (use OAuth2 Framework)
        http.oauth2ResourceServer(
                oauth2 -> oauth2.jwt(
//                        Customizer.withDefaults()
                        jwt -> jwt.jwtAuthenticationConverter(converter())
                )
        );

        http.httpBasic(Customizer.withDefaults());

        return http.build();

    }

    private JwtAuthenticationConverter converter() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();

        converter.setJwtGrantedAuthoritiesConverter(this::extractRealmRoles);

        return converter;
    }

    private Collection<GrantedAuthority> extractRealmRoles(Jwt jwt) {

        Map<String, Object> access = jwt.getClaimAsMap("realm_access");

        if (access == null || !(access.get("roles") instanceof List<?> roles)) {
            return List.of();
        }

        return roles.stream()
                .map(role -> (GrantedAuthority) new SimpleGrantedAuthority("ROLE_" + role))
                .toList();

    }

}
