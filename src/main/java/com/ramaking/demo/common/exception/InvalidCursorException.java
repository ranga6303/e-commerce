package com.ramaking.demo.common.exception;

public class InvalidCursorException extends BadRequestException {

    public InvalidCursorException() {
        super("INVALID_CURSOR", "Cursor is invalid");
    }
}
