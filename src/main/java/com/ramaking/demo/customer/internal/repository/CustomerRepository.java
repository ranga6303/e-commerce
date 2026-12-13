package com.ramaking.demo.customer.internal.repository;

import com.ramaking.demo.customer.internal.entity.Customer;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface CustomerRepository extends JpaRepository<Customer, UUID> {

    Optional<Customer> findByEmail(String email);

    long countByEmailVerifiedFalse();
}
