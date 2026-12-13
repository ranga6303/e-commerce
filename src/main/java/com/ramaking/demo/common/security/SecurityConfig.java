package com.ramaking.demo.common.security;

import com.ramaking.demo.common.exception.ProblemDetailFactory;
import com.ramaking.demo.common.exception.ProblemDetailWriter;
import com.ramaking.demo.common.idempotency.IdempotencyKeyFilter;
import com.ramaking.demo.common.web.RateLimitFilter;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableConfigurationProperties({JwtProperties.class, OperationalEndpointProperties.class})
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http,
                                            JwtAuthenticationFilter jwtAuthenticationFilter,
                                            RateLimitFilter rateLimitFilter,
                                            IdempotencyKeyFilter idempotencyKeyFilter,
                                            ProblemDetailWriter problemDetailWriter,
                                            OperationalEndpointProperties operationalEndpointProperties) throws Exception {
        return http
                .csrf(csrf -> csrf.ignoringRequestMatchers("/api/v1/**"))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/api/v1/auth/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/products/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/webhooks/razorpay").permitAll()
                        .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers("/actuator/**")
                        .access(new OperationalEndpointAuthorizationManager(operationalEndpointProperties))
                        .requestMatchers("/internal/operations/**")
                        .access(new OperatorEndpointAuthorizationManager(operationalEndpointProperties))
                        .requestMatchers("/api/v1/**").authenticated()
                        .anyRequest().permitAll())
                .exceptionHandling(handler -> handler
                        .authenticationEntryPoint((request, response, authException) -> problemDetailWriter.write(
                                response,
                                ProblemDetailFactory.unauthorized(request, "Authentication is required")))
                        .accessDeniedHandler((request, response, accessDeniedException) -> problemDetailWriter.write(
                                response,
                                ProblemDetailFactory.create(HttpStatus.FORBIDDEN, "Access is denied", "FORBIDDEN", request))))
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(rateLimitFilter, AuthorizationFilter.class)
                .addFilterAfter(idempotencyKeyFilter, RateLimitFilter.class)
                .build();
    }

    @Bean
    JwtAuthenticationFilter jwtAuthenticationFilter(JwtTokenProvider jwtTokenProvider,
                                                     ProblemDetailWriter problemDetailWriter,
                                                     OperationalEndpointProperties operationalEndpointProperties,
                                                     AccessTokenRevocationStore revocationStore) {
        return new JwtAuthenticationFilter(jwtTokenProvider, problemDetailWriter, operationalEndpointProperties,
                revocationStore);
    }

    @Bean
    FilterRegistrationBean<JwtAuthenticationFilter> jwtAuthenticationFilterRegistration(JwtAuthenticationFilter filter) {
        return disabled(filter);
    }

    @Bean
    FilterRegistrationBean<RateLimitFilter> rateLimitFilterRegistration(RateLimitFilter filter) {
        return disabled(filter);
    }

    @Bean
    FilterRegistrationBean<IdempotencyKeyFilter> idempotencyKeyFilterRegistration(IdempotencyKeyFilter filter) {
        return disabled(filter);
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    private static <T extends jakarta.servlet.Filter> FilterRegistrationBean<T> disabled(T filter) {
        FilterRegistrationBean<T> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }
}
