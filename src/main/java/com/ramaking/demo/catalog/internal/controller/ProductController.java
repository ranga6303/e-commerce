package com.ramaking.demo.catalog.internal.controller;

import com.ramaking.demo.catalog.api.ProductCatalogService;
import com.ramaking.demo.catalog.api.ProductSnapshot;
import com.ramaking.demo.common.web.CursorPage;
import com.ramaking.demo.common.exception.ResourceNotFoundException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/products")
public class ProductController {

    private final ProductCatalogService productCatalogService;

    public ProductController(ProductCatalogService productCatalogService) {
        this.productCatalogService = productCatalogService;
    }

    @GetMapping
    CursorPage<ProductSnapshot> browse(@RequestParam(required = false) String cursor,
                                      @RequestParam(required = false) Integer limit) {
        return productCatalogService.browse(cursor, limit);
    }

    @GetMapping("/{id}")
    ResponseEntity<ProductSnapshot> find(@PathVariable UUID id) {
        return productCatalogService.findActiveById(id)
                .map(ResponseEntity::ok)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));
    }
}
