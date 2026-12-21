package com.mycompiler.compiler_backend;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    // Turns a password into a BCrypt hash, and checks a password against a hash
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    // Where the logged-in user is remembered between requests: in the HTTP session
    @Bean
    public SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
                                                   SecurityContextRepository contextRepository,
                                                   OAuthSuccessHandler oAuthSuccessHandler) throws Exception {
        http
                // Uses the allowed-origins setting from WebConfig
                .cors(Customizer.withDefaults())

                // CSRF protection: every POST must carry the token that the server put in the XSRF-TOKEN cookie
                .csrf(csrf -> csrf
                        .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
                .addFilterAfter(new CsrfCookieFilter(), BasicAuthenticationFilter.class)

                .securityContext(context -> context.securityContextRepository(contextRepository))

                // Sign in with Google. Our own handler turns the Google login into a normal CodeRoom login.
                .oauth2Login(oauth -> oauth
                        .loginPage("/login.html")
                        .successHandler(oAuthSuccessHandler)
                        .failureUrl("/login.html?error=google"))

//                .authorizeHttpRequests(auth -> auth
//                        // creating a room needs a login. Everything else is protected in other ways
//                        // (room keys, roles, rate limits), so guests can still join with an invite link.
//                        .requestMatchers(HttpMethod.POST, "/api/rooms").authenticated()
//                        .anyRequest().permitAll())
                .authorizeHttpRequests(auth -> auth
                        // These need a login: creating a workspace, the owner tools (links, invitations),
                        // your list of workspaces and deleting one. Guests only use invite links, which need no login.
                        .requestMatchers(HttpMethod.POST, "/api/rooms", "/api/rooms/*/**").authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/api/rooms/*").authenticated()
//                        .requestMatchers("/api/my-rooms").authenticated()
                        .requestMatchers("/api/my-rooms", "/api/shared-rooms").authenticated()
                        .anyRequest().permitAll())

                // "not logged in" answers with 401 instead of a login page
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)));

        return http.build();
    }

    // Makes sure the XSRF-TOKEN cookie is written on the first visit
    static final class CsrfCookieFilter extends OncePerRequestFilter {
        @Override
        protected void doFilterInternal(HttpServletRequest request,
                                        HttpServletResponse response,
                                        FilterChain filterChain) throws ServletException, IOException {
            CsrfToken token = (CsrfToken) request.getAttribute("_csrf");
            if (token != null) token.getToken();   // reading the token makes Spring write the cookie
            filterChain.doFilter(request, response);
        }
    }
}