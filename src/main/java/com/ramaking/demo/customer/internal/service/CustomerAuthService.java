package com.ramaking.demo.customer.internal.service;

import com.ramaking.demo.common.exception.ConflictException;
import com.ramaking.demo.common.exception.BadRequestException;
import com.ramaking.demo.common.exception.UnauthorizedException;
import com.ramaking.demo.common.security.JwtTokenProvider;
import com.ramaking.demo.customer.api.CustomerInfo;
import com.ramaking.demo.customer.api.CustomerLookupService;
import com.ramaking.demo.customer.internal.entity.Customer;
import com.ramaking.demo.customer.internal.repository.CustomerRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
@EnableConfigurationProperties({AuthenticationProperties.class, EmailProperties.class})
public class CustomerAuthService implements CustomerLookupService {

    private final CustomerRepository customerRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;
    private final AuthSessionService sessions;
    private final EmailOutboxService emailOutbox;
    private final AuthenticationProperties authenticationProperties;
    private final EmailProperties emailProperties;
    private final JdbcTemplate jdbc;

    @Autowired
    public CustomerAuthService(CustomerRepository customerRepository,
                               PasswordEncoder passwordEncoder,
                               JwtTokenProvider jwtTokenProvider,
                               AuthSessionService sessions,
                               EmailOutboxService emailOutbox,
                               AuthenticationProperties authenticationProperties,
                               EmailProperties emailProperties,
                               JdbcTemplate jdbc) {
        this.customerRepository = customerRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtTokenProvider = jwtTokenProvider;
        this.sessions = sessions;
        this.emailOutbox = emailOutbox;
        this.authenticationProperties = authenticationProperties;
        this.emailProperties = emailProperties;
        this.jdbc = jdbc;
    }

    public CustomerAuthService(CustomerRepository customerRepository, PasswordEncoder passwordEncoder,
                               JwtTokenProvider jwtTokenProvider) {
        this(customerRepository, passwordEncoder, jwtTokenProvider, null, null, null, null, null);
    }

    @Transactional
    public AuthResponse register(String name, String email, String password, String defaultAddress) {
        validatePasswordForWrite(password);
        String normalizedEmail = normalizeEmail(email);
        if (customerRepository.findByEmail(normalizedEmail).isPresent()) {
            throw new ConflictException("CUSTOMER_EXISTS", "An account with that email already exists");
        }
        Customer customer = customerRepository.save(new Customer(
                name.trim(), normalizedEmail, passwordEncoder.encode(password), defaultAddress));
        customerRepository.flush();
        String raw = TokenGenerator.raw();
        if (jdbc != null) {
            jdbc.update("INSERT INTO email_verification_tokens (id, customer_id, token_hash, expires_at) "
                            + "VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), ?, DATE_ADD(NOW(6), INTERVAL 24 HOUR))",
                    UUID.randomUUID().toString(), customer.getId().toString(), TokenGenerator.hash(raw));
        }
        if (emailOutbox != null) emailOutbox.enqueue(customer.getEmail(), "Verify your email",
                emailProperties.getPublicBaseUrl() + emailProperties.getVerificationPath() + "?token=" + raw,
                "verify:" + customer.getId() + ":" + UUID.randomUUID());
        // Store only the digest; the raw token is included only in the local outbox body.
        // The outbox itself is protected from API reads and is delivered by the provider adapter.
        return new AuthResponse(null, customer.getId());
    }

    @Transactional
    public AuthResponse login(String email, String password) {
        Customer customer = customerRepository.findByEmail(normalizeEmail(email))
                .filter(candidate -> passwordEncoder.matches(password, candidate.getPasswordHash()))
                .orElseThrow(() -> new UnauthorizedException("Invalid email or password"));
        if (!customer.isEmailVerified()) {
            throw new UnauthorizedException("Invalid email or password");
        }
        return sessions.create(customer.getId());
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<CustomerInfo> findById(UUID customerId) {
        return customerRepository.findById(customerId)
                .map(customer -> new CustomerInfo(customer.getId(), customer.getName(), customer.getEmail(),
                        customer.getDefaultAddress()));
    }

    private static String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    static void validatePasswordForWrite(String password) {
        if (password == null || password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72) {
            throw new BadRequestException("INVALID_PASSWORD", "Password must be at most 72 UTF-8 bytes");
        }
    }
}
