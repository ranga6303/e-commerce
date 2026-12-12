package com.ramaking.demo.common.exception;

public class InsufficientStockException extends ConflictException {

    public InsufficientStockException() {
        super("INSUFFICIENT_STOCK", "Insufficient stock for one or more products");
    }
}
