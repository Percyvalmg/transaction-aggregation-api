package com.percyvalmasuku.txagg.ingestion;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Map;
import java.util.UUID;
import java.util.function.UnaryOperator;

/**
 * Signed test tokens for API tests, with no Keycloak: an RSA key made per run, its public half
 * served as a JWKS by a JDK {@code HttpServer}, so the service's own decoder checks signature,
 * issuer, audience and expiry exactly as in production. Nothing is mocked and no key is written down.
 */
final class TestTokens implements AutoCloseable {

    /** For contexts that never receive a token: the key set is fetched only when one arrives. */
    static final String UNUSED_JWK_SET_URI = "http://localhost:9/unused/jwks";
    static final String UNUSED_ISSUER = "https://issuer.example.invalid/realms/unused";

    static final String ISSUER = "https://keycloak.example.invalid/realms/txagg";
    static final String AUDIENCE = "txagg-api";

    private final RSAKey key;
    private final RSAKey stranger;
    private final HttpServer server;

    private TestTokens() {
        try {
            String kid = UUID.randomUUID().toString();
            key = new RSAKeyGenerator(2048).keyID(kid).generate();
            // Same key id, other key: a token it signs carries a valid-looking header and a bad signature.
            stranger = new RSAKeyGenerator(2048).keyID(kid).generate();
            byte[] jwks = new JWKSet(key.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/jwks", exchange -> {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, jwks.length);
                try (OutputStream body = exchange.getResponseBody()) {
                    body.write(jwks);
                }
            });
            server.start();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static TestTokens start() {
        return new TestTokens();
    }

    String jwkSetUri() {
        return "http://" + server.getAddress().getHostString() + ":" + server.getAddress().getPort() + "/jwks";
    }

    /** The {@code txagg.auth.*} properties of a context that accepts these tokens. */
    Map<String, Object> properties() {
        return Map.of("txagg.auth.jwk-set-uri", jwkSetUri(), "txagg.auth.issuer-uri", ISSUER);
    }

    /** A valid token for {@code customer}: right issuer and audience, five minutes left. */
    String forCustomer(UUID customer) {
        return sign(key, valid().claim("customer_id", customer.toString()).build());
    }

    /** A token for {@code customer} with its claims changed by {@code change}. */
    String forCustomer(UUID customer, UnaryOperator<JWTClaimsSet.Builder> change) {
        return sign(key, change.apply(valid().claim("customer_id", customer.toString())).build());
    }

    /** A valid token without a {@code customer_id} claim. */
    String withoutCustomer() {
        return sign(key, valid().build());
    }

    /** A token for {@code customer} signed by another key with the same key id. */
    String badSignature(UUID customer) {
        return sign(stranger, valid().claim("customer_id", customer.toString()).build());
    }

    private static JWTClaimsSet.Builder valid() {
        Instant now = Instant.now();
        return new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .audience(AUDIENCE)
                .subject(UUID.randomUUID().toString())
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plus(Duration.ofMinutes(5))));
    }

    private static String sign(RSAKey signingKey, JWTClaimsSet claims) {
        try {
            SignedJWT jwt = new SignedJWT(
                    new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(signingKey.getKeyID()).build(), claims);
            jwt.sign(new RSASSASigner(signingKey));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
