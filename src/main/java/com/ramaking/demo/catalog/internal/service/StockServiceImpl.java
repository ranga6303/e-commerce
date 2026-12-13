package com.ramaking.demo.catalog.internal.service;

import com.ramaking.demo.catalog.api.StockService;
import com.ramaking.demo.catalog.internal.repository.ProductRepository;
import com.ramaking.demo.common.exception.InsufficientStockException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.UUID;
import java.util.Comparator;

@Service
public class StockServiceImpl implements StockService {

    private final ProductRepository productRepository;

    public StockServiceImpl(ProductRepository productRepository) {
        this.productRepository = productRepository;
    }

    @Override
    @Transactional
    public void reserveStock(Map<UUID, Integer> productQuantities) {
        productQuantities.entrySet().stream()
                .sorted(Map.Entry.comparingByKey(Comparator.comparing(UUID::toString)))
                .forEach(entry -> {
            UUID id = entry.getKey();
            Integer quantity = entry.getValue();
            validateQuantity(quantity);
            if (productRepository.reserveStock(id, quantity) != 1) {
                throw new InsufficientStockException();
            }
        });
    }

    @Override
    @Transactional
    public void releaseStock(Map<UUID, Integer> productQuantities) {
        productQuantities.entrySet().stream()
                .sorted(Map.Entry.comparingByKey(Comparator.comparing(UUID::toString)))
                .forEach(entry -> {
            UUID id = entry.getKey();
            Integer quantity = entry.getValue();
            validateQuantity(quantity);
            productRepository.releaseStock(id, quantity);
        });
    }

    private static void validateQuantity(Integer quantity) {
        if (quantity == null || quantity < 1) {
            throw new IllegalArgumentException("Quantity must be positive");
        }
    }
}
