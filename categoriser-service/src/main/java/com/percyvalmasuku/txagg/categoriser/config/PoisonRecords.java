package com.percyvalmasuku.txagg.categoriser.config;

import com.microsoft.kiota.ApiException;
import com.percyvalmasuku.txagg.categoriser.adapter.in.kafka.InvalidEventException;
import java.io.IOException;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import org.springframework.kafka.support.serializer.DeserializationException;

/**
 * Which failed records go to the dead-letter topic (AD-6): only those no retry can fix. A record
 * that fails because the registry, the broker or anything else is out of reach is retried.
 */
final class PoisonRecords {

    /** Registry answers about our access or its load, not about the record. */
    private static final Set<Integer> TRANSIENT_CLIENT_STATUSES = Set.of(401, 403, 408, 429);

    private static final Set<String> CLIENT_STACK_PACKAGES = Set.of("io.netty.", "io.vertx.");

    private static final Set<String> NETWORK_PACKAGES =
            Set.of("java.net.", "java.nio.channels.", "io.netty.", "io.vertx.");

    private static final int MAX_CAUSES = 32;

    private PoisonRecords() {}

    /**
     * True for an {@link InvalidEventException}, and for a {@link DeserializationException} whose
     * cause is not the registry being unreachable: the shared {@code ErrorHandlingDeserializer}
     * reports both a corrupt value and a registry outage as a deserialisation failure.
     */
    static boolean isPoison(Throwable failure) {
        if (first(failure, InvalidEventException.class).isPresent()) {
            return true;
        }
        return first(failure, DeserializationException.class)
                .map(deserialisation -> !registryOutage(deserialisation.getCause()))
                .orElse(false);
    }

    /** Safe to log: the invalid field's name, or the class of the deserialisation failure. */
    static String reason(Throwable failure) {
        return first(failure, InvalidEventException.class)
                .map(Throwable::getMessage)
                .or(() -> first(failure, DeserializationException.class)
                        .map(e -> "not deserialisable: " + Optional.ofNullable(e.getCause())
                                .orElse(e).getClass().getName()))
                .orElseGet(() -> failure.getClass().getName());
    }

    /**
     * The registry did not answer: a timeout, a network failure of its HTTP client, a server error,
     * or a 401, 403, 408 or 429. A real answer about the record (such as 404, an unknown schema id)
     * is not an outage, and neither is an I/O failure reading the record's own bytes.
     */
    static boolean registryOutage(Throwable failure) {
        return causes(failure).anyMatch(cause -> switch (cause) {
            case ApiException api -> api.getResponseStatusCode() <= 0
                    || api.getResponseStatusCode() >= 500
                    || TRANSIENT_CLIENT_STATUSES.contains(api.getResponseStatusCode());
            case TimeoutException _ -> true;
            default -> fromNetworkStack(cause);
        });
    }

    /** Any failure of the registry client's Netty or Vert.x stack; a JDK I/O failure only from the network. */
    private static boolean fromNetworkStack(Throwable cause) {
        String type = cause.getClass().getName();
        Set<String> packages = cause instanceof IOException ? NETWORK_PACKAGES : CLIENT_STACK_PACKAGES;
        return packages.stream().anyMatch(type::startsWith);
    }

    private static <T extends Throwable> Optional<T> first(Throwable failure, Class<T> type) {
        return causes(failure).filter(type::isInstance).map(type::cast).findFirst();
    }

    /** The failure and its causes; bounded, so a cyclic chain cannot hang the consumer thread. */
    private static Stream<Throwable> causes(Throwable failure) {
        return Stream.iterate(failure, Objects::nonNull, cause -> cause.getCause() == cause ? null : cause.getCause())
                .limit(MAX_CAUSES);
    }
}
