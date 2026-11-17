package com.percyvalmasuku.txagg.query.config;

import com.microsoft.kiota.ApiException;
import com.percyvalmasuku.txagg.query.adapter.in.kafka.InvalidEventException;
import java.io.IOException;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import org.springframework.kafka.support.serializer.DeserializationException;

/**
 * Tells a record that can never be applied from one that failed on infrastructure (AD-6). Only the
 * first goes to the dead-letter topic; the second is retried until the database, registry or broker
 * is back.
 */
final class ListenerFailures {

    private static final int FIRST_SERVER_ERROR = 500;
    /** Client statuses that describe the registry or our access to it, not the record: retried. */
    private static final Set<Integer> OUTAGE_STATUSES = Set.of(401, 403, 408, 429);

    private ListenerFailures() {}

    /**
     * True for a record that retrying cannot fix: an {@link InvalidEventException}, or a
     * {@link DeserializationException} not caused by the registry being out of reach. The
     * {@code ErrorHandlingDeserializer} reports a registry outage as a deserialisation failure, so
     * its cause decides. Every other failure (database, broker, a bug) is retried.
     */
    static boolean isPoison(Throwable failure) {
        if (find(failure, InvalidEventException.class) != null) {
            return true;
        }
        DeserializationException deserialization = find(failure, DeserializationException.class);
        return deserialization != null && !registryUnreachable(deserialization.getCause());
    }

    /**
     * Why a poison record was dead-lettered, safe to log: the field an {@link InvalidEventException}
     * names (never its value), or the class of the deserialisation failure.
     */
    static String reason(Throwable failure) {
        InvalidEventException invalid = find(failure, InvalidEventException.class);
        if (invalid != null) {
            return invalid.getMessage();
        }
        DeserializationException deserialization = find(failure, DeserializationException.class);
        Throwable cause = deserialization != null && deserialization.getCause() != null
                ? deserialization.getCause()
                : failure;
        return "not deserialisable (" + cause.getClass().getName() + ")";
    }

    /**
     * The registry did not answer: a network failure or timeout of its HTTP client (Vert.x on
     * Netty), a server error, or 401, 403, 408 or 429 (credentials, timeout, throttling). A registry
     * answer such as "unknown schema id" (404) is not, and
     * neither is an I/O failure reading the record's own bytes (a truncated value).
     */
    static boolean registryUnreachable(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = next(cause)) {
            if (cause instanceof ApiException api) {
                int status = api.getResponseStatusCode();
                return status <= 0 || status >= FIRST_SERVER_ERROR || OUTAGE_STATUSES.contains(status);
            }
            if (cause instanceof TimeoutException || isNetworkFailure(cause)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isNetworkFailure(Throwable cause) {
        String name = cause.getClass().getName();
        boolean network = cause instanceof IOException
                && (name.startsWith("java.net.") || name.startsWith("java.nio.channels."));
        return network || name.startsWith("io.netty.") || name.startsWith("io.vertx.");
    }

    private static <T extends Throwable> T find(Throwable failure, Class<T> type) {
        for (Throwable cause = failure; cause != null; cause = next(cause)) {
            if (type.isInstance(cause)) {
                return type.cast(cause);
            }
        }
        return null;
    }

    private static Throwable next(Throwable cause) {
        return cause.getCause() == cause ? null : cause.getCause();
    }
}
