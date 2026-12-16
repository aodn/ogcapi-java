package au.org.aodn.ogcapi.server.core.service.sse;

import au.org.aodn.ogcapi.server.core.exception.GeoserverFieldsNotFoundException;
import au.org.aodn.ogcapi.server.core.exception.UnauthorizedServerException;
import au.org.aodn.ogcapi.server.core.exception.WfsFilterNotSupportedException;
import au.org.aodn.ogcapi.server.core.model.enumeration.SseEventName;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Shared error handling for every SSE stream created by SseStreamHandler. It categorises the
 * failure, runs the caller's cleanup, tells the client, and completes the emitter.
 */
@Slf4j
public class SseErrorHandler {
    private static final Set<SseEmitter> handledEmitters = Collections.newSetFromMap(new ConcurrentHashMap<>());

    private enum ErrorType {
        UPSTREAM_SERVER_ERROR,
        NETWORK_ERROR,
        VALIDATION_ERROR,
        UNAUTHORIZED_SERVER_ERROR,
        DOWNLOADABLE_FIELDS_ERROR,
        WFS_FILTER_NOT_SUPPORTED_ERROR,
        UNKNOWN_ERROR
    }

    public static void handleError(Exception e, String uuid, SseEmitter emitter, Runnable cleanupFunction) {
        // Prevent double handling
        if (!handledEmitters.add(emitter)) {
            return;
        }

        try {
            ErrorType errorType = categorizeError(e);

            // Clean up any resources that exist
            if (cleanupFunction != null) {
                try {
                    cleanupFunction.run();
                } catch (Exception cleanupException) {
                    log.warn("Cleanup function failed for UUID: {}", uuid, cleanupException);
                }
            }

            switch (errorType) {
                case UPSTREAM_SERVER_ERROR -> {
                    // ERROR level so New Relic can alert on failed streams and identify
                    // the problematic upstream server (the URL is in the exception message).
                    log.error("Upstream server error during SSE stream for UUID {}", uuid, e);
                    emitter.send(SseEmitter.event()
                            .name(SseEventName.ERROR.getValue())
                            .data(Map.of(
                                    "message", "Upstream server error",
                                    "timestamp", System.currentTimeMillis()
                            )));
                    emitter.completeWithError(e);
                }

                case NETWORK_ERROR -> {
                    log.warn("Client disconnected for UUID: {}", uuid);
                    emitter.completeWithError(e);

                }
                case VALIDATION_ERROR -> {
                    log.warn("Invalid parameter error for UUID {}: {}", uuid, e.getMessage());
                    emitter.send(SseEmitter.event()
                            .name(SseEventName.ERROR.getValue())
                            .data(Map.of(
                                    "message", "Invalid parameter error",
                                    "timestamp", System.currentTimeMillis()
                            )));
                    emitter.completeWithError(e);
                }

                case UNAUTHORIZED_SERVER_ERROR -> {
                    log.warn("Unauthorized upstream server for UUID {}", uuid, e);
                    emitter.send(SseEmitter.event()
                            .name(SseEventName.ERROR.getValue())
                            .data(Map.of(
                                    "message", "Unauthorized upstream server",
                                    "timestamp", System.currentTimeMillis()
                            )));
                    emitter.completeWithError(e);
                }

                case DOWNLOADABLE_FIELDS_ERROR -> {
                    log.warn("No downloadable fields found for UUID {}", uuid, e);
                    emitter.send(SseEmitter.event()
                            .name(SseEventName.ERROR.getValue())
                            .data(Map.of(
                                    "message", "No downloadable fields found",
                                    "timestamp", System.currentTimeMillis()
                            )));
                    emitter.completeWithError(e);
                }

                case WFS_FILTER_NOT_SUPPORTED_ERROR -> {
                    // WfsServer.checkFiltersSupported already logged the layer and the missing filters
                    log.warn("WFS filter not supported for UUID {}: {}", uuid, e.getMessage());
                    // The portal shows this message to the user and adds the support contact itself
                    emitter.send(SseEmitter.event()
                            .name(SseEventName.ERROR.getValue())
                            .data(Map.of(
                                    "message", e.getMessage(),
                                    "timestamp", System.currentTimeMillis()
                            )));
                    emitter.completeWithError(e);
                }

                case UNKNOWN_ERROR -> {
                    log.error("Unknown error during SSE stream for UUID {}", uuid, e);
                    emitter.send(SseEmitter.event()
                            .name(SseEventName.ERROR.getValue())
                            .data(Map.of(
                                    "message", "Unknown error: " + e.getMessage(),
                                    "timestamp", System.currentTimeMillis()
                            )));
                    emitter.completeWithError(e);
                }

            }
        } catch (Exception ex) {
            // If we can't handle the error, just log and complete
            log.warn("Error handling failed for UUID: {}", uuid, ex);
            emitter.complete();
        } finally {
            handledEmitters.remove(emitter);
        }
    }

    private static ErrorType categorizeError(Exception e) {
        // The upstream server rejected the request (4xx/5xx). Must be checked before
        // the network heuristics below so a failing server is never mistaken for a
        // client disconnect.
        if (e instanceof HttpStatusCodeException) {
            return ErrorType.UPSTREAM_SERVER_ERROR;
        }

        if (e instanceof IOException || e instanceof IllegalStateException || e.getMessage() != null && (
                e.getMessage().contains("Broken pipe") ||
                        e.getMessage().contains("Connection reset") ||
                        e.getMessage().contains("disconnected client"))) {
            return ErrorType.NETWORK_ERROR;
        }

        // Input validation errors
        if (e instanceof IllegalArgumentException) {
            return ErrorType.VALIDATION_ERROR;
        }

        // Unauthorized upstream server error
        if (e instanceof UnauthorizedServerException) {
            return ErrorType.UNAUTHORIZED_SERVER_ERROR;
        }

        // Downloadable fields not found error
        if (e instanceof GeoserverFieldsNotFoundException) {
            return ErrorType.DOWNLOADABLE_FIELDS_ERROR;
        }

        // The WFS layer can't apply a filter the user set
        if (e instanceof WfsFilterNotSupportedException) {
            return ErrorType.WFS_FILTER_NOT_SUPPORTED_ERROR;
        }

        // Default to Unknow error for unexpected errors
        return ErrorType.UNKNOWN_ERROR;
    }
}
