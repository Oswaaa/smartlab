package com.smartlab.global.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertEquals;

class UnhandledApiExceptionHandlerTest {

    private final UnhandledApiExceptionHandler handler = new UnhandledApiExceptionHandler();

    @Test
    void clientDisconnectedExceptionDoesNotCreateAnErrorResponse() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/device/model/list");
        AsyncRequestNotUsableException exception = new AsyncRequestNotUsableException(
                "Response not usable", new IOException("Connection reset by peer"));

        assertNull(handler.handle(exception, request));
    }

    @Test
    void regularUnhandledExceptionStillReturnsInternalServerError() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/device/model/list");

        var response = handler.handle(new IllegalStateException("database unavailable"), request);

        assertEquals(500, response.getStatusCode().value());
    }
}
