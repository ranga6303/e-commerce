package com.ramaking.demo.cart;

import com.ramaking.demo.cart.internal.entity.ShoppingCart;
import com.ramaking.demo.cart.internal.repository.ShoppingCartRepository;
import com.ramaking.demo.cart.internal.service.CartServiceImpl;
import com.ramaking.demo.catalog.api.ProductCatalogService;
import com.ramaking.demo.catalog.api.ProductSnapshot;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CartServiceImplTest {

    @Test
    void addItemBuildsSummaryUsingCatalogSnapshot() {
        ShoppingCartRepository repository = mock(ShoppingCartRepository.class);
        ProductCatalogService catalog = mock(ProductCatalogService.class);
        UUID customerId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        ShoppingCart cart = new ShoppingCart(customerId);
        ProductSnapshot product = new ProductSnapshot(productId, "Keyboard", 499900L, 5, true);
        when(repository.findByCustomerId(customerId)).thenReturn(Optional.of(cart));
        when(repository.save(any(ShoppingCart.class))).thenReturn(cart);
        when(catalog.getProductSnapshots(Set.of(productId))).thenReturn(java.util.Map.of(productId, product));

        var summary = new CartServiceImpl(repository, catalog).addItem(customerId, productId, 2);

        assertThat(summary.items()).hasSize(1);
        assertThat(summary.items().getFirst().subtotalInPaise()).isEqualTo(999800L);
        assertThat(summary.totalInPaise()).isEqualTo(999800L);
    }
}
