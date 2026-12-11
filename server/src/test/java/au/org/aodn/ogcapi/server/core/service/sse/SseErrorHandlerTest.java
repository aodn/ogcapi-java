package au.org.aodn.ogcapi.server.core.service.sse;

import au.org.aodn.ogcapi.server.core.exception.GeoserverFieldsNotFoundException;
import au.org.aodn.ogcapi.server.core.exception.UnauthorizedServerException;
import au.org.aodn.ogcapi.server.core.exception.WfsFilterNotSupportedException;
import au.org.aodn.ogcapi.server.core.util.TestLogAppender;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

public class SseErrorHandlerTest {

    protected TestLogAppender logAppender;

    @BeforeEach
    void attachLogAppender() {
        logAppender = TestLogAppender.attachTo(SseErrorHandler.class);
    }

    @AfterEach
    void detachLogAppender() {
        logAppender.detachFrom(SseErrorHandler.class);
    }

    /**
     * An upstream server error status must be logged at ERROR level (so New
     * Relic can pick it up), sent to the client as an SSE error event, and must
     * not be mistaken for a client disconnect.
     */
    @Test
    void verifyUpstreamServerErrorLoggedAtErrorLevel() throws IOException {
        SseEmitter emitter = mock(SseEmitter.class);

        SseErrorHandler.handleError(
                new HttpServerErrorException(HttpStatus.INTERNAL_SERVER_ERROR),
                "uuid-123", emitter, null);

        List<LogEvent> errors = logAppender.eventsAtLevel(Level.ERROR);
        assertEquals(1, errors.size());
        assertTrue(errors.get(0).getMessage().getFormattedMessage().contains("uuid-123"));
        assertNotNull(errors.get(0).getThrown(), "stack trace expected in error log");

        verify(emitter, times(1)).send(any(SseEmitter.SseEventBuilder.class));
        verify(emitter, times(1)).completeWithError(any());
    }

    /**
     * An unexpected exception must be logged at ERROR level too.
     */
    @Test
    void verifyUnknownErrorLoggedAtErrorLevel() throws IOException {
        SseEmitter emitter = mock(SseEmitter.class);

        SseErrorHandler.handleError(new RuntimeException("boom"), "uuid-123", emitter, null);

        assertEquals(1, logAppender.eventsAtLevel(Level.ERROR).size());
        verify(emitter, times(1)).send(any(SseEmitter.SseEventBuilder.class));
        verify(emitter, times(1)).completeWithError(any());
    }

    /**
     * An upstream server that is not authorized must be logged at WARN with the
     * exception attached (its message names the server) and reported to the
     * client, without raising an ERROR alert.
     */
    @Test
    void verifyUnauthorizedServerLoggedAtWarnLevel() throws IOException {
        SseEmitter emitter = mock(SseEmitter.class);

        SseErrorHandler.handleError(
                new UnauthorizedServerException("Server http://not-allowed/wfs is not authorized"),
                "uuid-123", emitter, null);

        assertTrue(logAppender.eventsAtLevel(Level.ERROR).isEmpty());
        List<LogEvent> warns = logAppender.eventsAtLevel(Level.WARN);
        assertEquals(1, warns.size());
        assertTrue(warns.get(0).getMessage().getFormattedMessage().contains("uuid-123"));
        assertNotNull(warns.get(0).getThrown(), "exception expected in log for server identification");

        verify(emitter, times(1)).send(any(SseEmitter.SseEventBuilder.class));
        verify(emitter, times(1)).completeWithError(any());
    }

    /**
     * No downloadable fields found must be logged at WARN with the exception
     * attached and reported to the client, without raising an ERROR alert; the
     * per-server failures behind it are logged separately by WfsServer.
     */
    @Test
    void verifyDownloadableFieldsNotFoundLoggedAtWarnLevel() throws IOException {
        SseEmitter emitter = mock(SseEmitter.class);

        SseErrorHandler.handleError(
                new GeoserverFieldsNotFoundException("No downloadable fields found for all url"),
                "uuid-123", emitter, null);

        assertTrue(logAppender.eventsAtLevel(Level.ERROR).isEmpty());
        List<LogEvent> warns = logAppender.eventsAtLevel(Level.WARN);
        assertEquals(1, warns.size());
        assertTrue(warns.get(0).getMessage().getFormattedMessage().contains("uuid-123"));
        assertNotNull(warns.get(0).getThrown(), "exception expected in log");

        verify(emitter, times(1)).send(any(SseEmitter.SseEventBuilder.class));
        verify(emitter, times(1)).completeWithError(any());
    }

    /**
     * A WFS layer that can't apply a filter must send the exception message to the client as
     * it is, since the portal shows it to the user. It is a data issue, so WARN, not ERROR.
     */
    @Test
    void verifyWfsFilterNotSupportedSendsMessageAtWarnLevel() throws IOException {
        SseEmitter emitter = mock(SseEmitter.class);
        WfsFilterNotSupportedException e = new WfsFilterNotSupportedException(true, true);

        SseErrorHandler.handleError(e, "uuid-123", emitter, null);

        assertTrue(logAppender.eventsAtLevel(Level.ERROR).isEmpty());
        List<LogEvent> warns = logAppender.eventsAtLevel(Level.WARN);
        assertEquals(1, warns.size());
        assertTrue(warns.get(0).getMessage().getFormattedMessage().contains("uuid-123"));

        ArgumentCaptor<SseEmitter.SseEventBuilder> event = ArgumentCaptor.forClass(SseEmitter.SseEventBuilder.class);
        verify(emitter, times(1)).send(event.capture());
        String sent = event.getValue().build().stream()
                .map(part -> String.valueOf(part.getData()))
                .collect(Collectors.joining());
        assertTrue(sent.contains("event:error"), "Expected an error event in: " + sent);
        assertTrue(sent.contains(e.getMessage()), "Expected the message for the user in: " + sent);
        verify(emitter, times(1)).completeWithError(any());
    }

    /**
     * A client disconnect stays at WARN level so New Relic error alerting is not
     * flooded with failures that are not server problems.
     */
    @Test
    void verifyClientDisconnectStaysAtWarnLevel() {
        SseEmitter emitter = mock(SseEmitter.class);

        SseErrorHandler.handleError(new IOException("Broken pipe"), "uuid-123", emitter, null);

        assertTrue(logAppender.eventsAtLevel(Level.ERROR).isEmpty());
        assertEquals(1, logAppender.eventsAtLevel(Level.WARN).size());
        verify(emitter, times(1)).completeWithError(any());
    }
}
