package com.ramaking.demo.customer.internal.entity;

import com.ramaking.demo.common.persistence.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

@Entity
@Table(name = "customers")
public class Customer extends BaseEntity {

    @Column(nullable = false)
    private String name;

    @Column(nullable = false, unique = true)
    private String email;

    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @Column(name = "default_address")
    private String defaultAddress;

    @Column(name = "email_verified", nullable = false)
    private boolean emailVerified;

    protected Customer() {
    }

    public Customer(String name, String email, String passwordHash, String defaultAddress) {
        this.name = name;
        this.email = email;
        this.passwordHash = passwordHash;
        this.defaultAddress = defaultAddress;
    }

    public String getName() { return name; }
    public String getEmail() { return email; }
    public String getPasswordHash() { return passwordHash; }
    public String getDefaultAddress() { return defaultAddress; }
    public boolean isEmailVerified() { return emailVerified; }
    public void markEmailVerified() { this.emailVerified = true; }
}
