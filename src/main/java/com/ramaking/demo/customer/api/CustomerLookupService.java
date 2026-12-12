package com.ramaking.demo.customer.api;

import java.util.Optional;
import java.util.UUID;

public interface CustomerLookupService {

    Optional<CustomerInfo> findById(UUID customerId);
}
