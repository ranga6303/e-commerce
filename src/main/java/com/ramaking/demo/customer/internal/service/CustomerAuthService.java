package com.ramaking.demo.customer.internal.service;

import com.ramaking.demo.common.exception.ConflictException;
import com.ramaking.demo.common.exception.UnauthorizedException;
import com.ramaking.demo.common.security.JwtTokenProvider;
import com.ramaking.demo.customer.api.CustomerInfo;
import com.ramaking.demo.customer.api.CustomerLookupService;
import com.ramaking.demo.customer.internal.entity.Customer;
import com.ramaking.demo.customer.internal.repository.CustomerRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
public class CustomerAuthService implements CustomerLookupService {

    private final CustomerRepository customerRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;

    public CustomerAuthService(CustomerRepository customerRepository,
                               PasswordEncoder passwordEncoder,
                               JwtTokenProvider jwtTokenProvider) {
        this.customerRepository = customerRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtTokenProvider = jwtTokenProvider;
    }

    @Transactional
    public AuthResponse register(String name, String email, String password, String defaultAddress) {
        String normalizedEmail = normalizeEmail(email);
        if (customerRepository.findByEmail(normalizedEmail).isPresent()) {
            throw new ConflictException("CUSTOMER_EXISTS", "An account with that email already exists");
        }
        Customer customer = customerRepository.save(new Customer(
                name.trim(), normalizedEmail, passwordEncoder.encode(password), defaultAddress));
        return new AuthResponse(jwtTokenProvider.generateToken(customer.getId()), customer.getId());
    }

    @Transactional(readOnly = true)
    public AuthResponse login(String email, String password) {
        Customer customer = customerRepository.findByEmail(normalizeEmail(email))
                .filter(candidate -> passwordEncoder.matches(password, candidate.getPasswordHash()))
                .orElseThrow(() -> new UnauthorizedException("Invalid email or password"));
        return new AuthResponse(jwtTokenProvider.generateToken(customer.getId()), customer.getId());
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
}
