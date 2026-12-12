package com.ramaking.demo.customer;

import com.ramaking.demo.common.security.JwtTokenProvider;
import com.ramaking.demo.customer.internal.entity.Customer;
import com.ramaking.demo.customer.internal.repository.CustomerRepository;
import com.ramaking.demo.customer.internal.service.CustomerAuthService;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CustomerAuthServiceTest {

    @Test
    void registerHashesPasswordAndReturnsJwt() {
        CustomerRepository repository = mock(CustomerRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtTokenProvider tokens = mock(JwtTokenProvider.class);
        UUID id = UUID.randomUUID();
        when(repository.findByEmail("person@example.com")).thenReturn(Optional.empty());
        when(encoder.encode("password123")).thenReturn("bcrypt-hash");
        when(repository.save(any(Customer.class))).thenAnswer(invocation -> {
            Customer customer = invocation.getArgument(0);
            customer.setId(id);
            return customer;
        });
        when(tokens.generateToken(id)).thenReturn("jwt-token");

        var response = new CustomerAuthService(repository, encoder, tokens)
                .register(" Person ", "PERSON@example.com", "password123", null);

        assertThat(response.token()).isEqualTo("jwt-token");
        assertThat(response.customerId()).isEqualTo(id);
    }
}
