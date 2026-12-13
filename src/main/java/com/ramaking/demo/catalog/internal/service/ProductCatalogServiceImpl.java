package com.ramaking.demo.catalog.internal.service;

import com.ramaking.demo.catalog.api.ProductCatalogService;
import com.ramaking.demo.catalog.api.ProductSnapshot;
import com.ramaking.demo.catalog.internal.entity.Product;
import com.ramaking.demo.catalog.internal.repository.ProductRepository;
import com.ramaking.demo.common.exception.ResourceNotFoundException;
import com.ramaking.demo.common.web.CursorPage;
import com.ramaking.demo.common.web.KeysetCursor;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class ProductCatalogServiceImpl implements ProductCatalogService {

    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 100;
    private final ProductRepository productRepository;

    public ProductCatalogServiceImpl(ProductRepository productRepository) {
        this.productRepository = productRepository;
    }

    @Override
    public CursorPage<ProductSnapshot> browse(String cursor, Integer requestedLimit) {
        int limit = KeysetCursor.limit(requestedLimit, DEFAULT_LIMIT, MAX_LIMIT);
        var position = KeysetCursor.decode(cursor);
        var products = position.isPresent()
                ? productRepository.findActiveAfter(position.get().createdAt(), position.get().id(), PageRequest.of(0, limit + 1))
                : productRepository.findActive(PageRequest.of(0, limit + 1));
        var snapshots = products.stream().map(this::snapshot).toList();
        var createdAtById = products.stream().collect(Collectors.toMap(Product::getId, Product::getCreatedAt));
        return KeysetCursor.page(snapshots, limit, snapshot -> createdAtById.get(snapshot.id()), ProductSnapshot::id);
    }

    @Override
    @Cacheable(cacheNames = "products", key = "#productId", unless = "#result == null")
    public Optional<ProductSnapshot> findActiveById(UUID productId) {
        return productRepository.findActiveById(productId).map(this::snapshot);
    }

    @Override
    public Map<UUID, ProductSnapshot> getProductSnapshots(Set<UUID> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            return Map.of();
        }
        return productRepository.findAllById(productIds).stream()
                .filter(Product::isActive)
                .collect(Collectors.toMap(Product::getId, this::snapshot, (left, right) -> left, LinkedHashMap::new));
    }

    public ProductSnapshot requireActive(UUID productId) {
        return findActiveById(productId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));
    }

    private ProductSnapshot snapshot(Product product) {
        return new ProductSnapshot(product.getId(), product.getTitle(), product.getPriceInPaise(),
                product.getStockQuantity(), product.isActive());
    }
}
