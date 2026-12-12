package com.ramaking.demo.catalog.api;

import java.util.Map;
import java.util.UUID;

public interface StockService {

    void reserveStock(Map<UUID, Integer> productQuantities);

    void releaseStock(Map<UUID, Integer> productQuantities);
}
