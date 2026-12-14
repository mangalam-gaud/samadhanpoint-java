package com.samadhanpoint.config;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class GlobalExceptionHandlerTest {
    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void returnsCleanErrorPayloadsWithoutStackTraces() {
        ResponseEntity<Map<String, Object>> missing = handler.missingParam(
                new MissingServletRequestParameterException("lat", "double"));
        assertEquals(HttpStatus.BAD_REQUEST, missing.getStatusCode());
        assertEquals(false, missing.getBody().get("success"));

        ResponseEntity<Map<String, Object>> large = handler.uploadTooLarge(
                new MaxUploadSizeExceededException(5_000_000));
        assertEquals(HttpStatus.PAYLOAD_TOO_LARGE, large.getStatusCode());
        assertEquals(false, large.getBody().get("success"));

        ResponseEntity<Map<String, Object>> server = handler.unhandled(new RuntimeException("secret SQL detail"));
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, server.getStatusCode());
        assertFalse(String.valueOf(server.getBody().get("error")).contains("secret SQL detail"));
    }
}
