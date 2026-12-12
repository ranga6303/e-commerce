package com.ramaking.demo.catalog.api;

import com.ramaking.demo.common.web.CursorPage;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface ProductCatalogService {

    CursorPage<ProductSnapshot> browse(String cursor, Integer limit);

    Optional<ProductSnapshot> findActiveById(UUID productId);

    Map<UUID, ProductSnapshot> getProductSnapshots(Set<UUID> productIds);
}
