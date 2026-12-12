package com.ramaking.demo.catalog;

import com.ramaking.demo.catalog.internal.repository.ProductRepository;
import com.ramaking.demo.catalog.internal.service.StockServiceImpl;
import com.ramaking.demo.common.exception.InsufficientStockException;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StockServiceTest {

    @Test
    void reserveUsesAtomicRepositoryUpdateAndRejectsInsufficientStock() {
        ProductRepository repository = mock(ProductRepository.class);
        UUID productId = UUID.randomUUID();
        when(repository.reserveStock(productId, 2)).thenReturn(0);

        assertThatThrownBy(() -> new StockServiceImpl(repository)
                .reserveStock(Map.of(productId, 2)))
                .isInstanceOf(InsufficientStockException.class);
        verify(repository).reserveStock(productId, 2);
    }
}
