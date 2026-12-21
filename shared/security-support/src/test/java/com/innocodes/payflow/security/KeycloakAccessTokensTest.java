package com.innocodes.payflow.security;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.*;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.*;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

import static org.junit.jupiter.api.Assertions.*;

/** The strict access-token contract: anything not exactly right is rejected. */
class KeycloakAccessTokensTest {
    static final String ISSUER = "https://identity.test/realms/payflow";
    static final String AUDIENCE = "payflow-wallet-api";
    static final RSAKey KEY;
    static final RSAKey ATTACKER;
    static final HttpServer JWKS;
    static {
        try {
            KEY = new RSAKeyGenerator(2048).keyID("trusted").generate();
            ATTACKER = new RSAKeyGenerator(2048).keyID("trusted").generate();
            JWKS = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            JWKS.createContext("/jwks", exchange -> {
                byte[] bytes = new JWKSet(KEY.toPublicJWK()).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (var output = exchange.getResponseBody()) { output.write(bytes); }
            });
            JWKS.start();
        } catch (Exception exception) { throw new ExceptionInInitializerError(exception); }
    }

    final JwtDecoder decoder = KeycloakAccessTokens.decoder(ISSUER, "http://127.0.0.1:" + JWKS.getAddress().getPort() + "/jwks", AUDIENCE);

    @AfterAll static void stopFixture() { JWKS.stop(0); }

    static Map<String, Object> claims() {
        var claims = new HashMap<String, Object>();
        claims.put("iss", ISSUER);
        claims.put("sub", "customer-a");
        claims.put("azp", "payflow-wallet-portal");
        claims.put("aud", List.of(AUDIENCE));
        claims.put("typ", "Bearer");
        claims.put("iat", Date.from(Instant.now().minusSeconds(5)));
        claims.put("exp", Date.from(Instant.now().plusSeconds(300)));
        return claims;
    }

    static String token(Map<String, Object> claims) throws Exception { return token(claims, KEY, JWSAlgorithm.RS256); }
    static String token(Map<String, Object> claims, RSAKey key, JWSAlgorithm algorithm) throws Exception {
        var builder = new JWTClaimsSet.Builder();
        claims.forEach(builder::claim);
        var jwt = new SignedJWT(new JWSHeader.Builder(algorithm).keyID(key.getKeyID()).type(JOSEObjectType.JWT).build(), builder.build());
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    void rejected(String token) { assertThrows(JwtException.class, () -> decoder.decode(token)); }

    @Test void acceptsAValidToken() throws Exception { assertEquals("customer-a", decoder.decode(token(claims())).getSubject()); }
    @Test void rejectsWrongSignature() throws Exception { rejected(token(claims(), ATTACKER, JWSAlgorithm.RS256)); }
    @Test void rejectsUnapprovedAlgorithm() throws Exception { rejected(token(claims(), KEY, JWSAlgorithm.RS512)); }
    @Test void rejectsMalformedToken() { rejected("not-a-jwt"); }
    @Test void rejectsWrongIssuer() throws Exception { var c = claims(); c.put("iss", "https://attacker.test"); rejected(token(c)); }
    @Test void rejectsWrongAudience() throws Exception { var c = claims(); c.put("aud", List.of("another-api")); rejected(token(c)); }
    @Test void rejectsExpiredToken() throws Exception { var c = claims(); c.put("exp", Date.from(Instant.now().minusSeconds(120))); rejected(token(c)); }
    @Test void rejectsFutureNotBefore() throws Exception { var c = claims(); c.put("nbf", Date.from(Instant.now().plusSeconds(120))); rejected(token(c)); }
    @Test void rejectsFutureIssuedAt() throws Exception { var c = claims(); c.put("iat", Date.from(Instant.now().plusSeconds(120))); rejected(token(c)); }
    @Test void rejectsIdToken() throws Exception { var c = claims(); c.put("typ", "ID"); rejected(token(c)); }
    @Test void rejectsBlankSubject() throws Exception { var c = claims(); c.put("sub", " "); rejected(token(c)); }

    @ParameterizedTest @ValueSource(strings = {"iss", "sub", "aud", "azp", "typ", "exp", "iat"})
    void rejectsMissingRequiredClaim(String name) throws Exception { var c = claims(); c.remove(name); rejected(token(c)); }

    @ParameterizedTest @ValueSource(strings = {"sub", "azp", "scope", "resource_access"})
    void rejectsMalformedClaims(String name) throws Exception { var c = claims(); c.put(name, 123); rejected(token(c)); }

    @Test void unsignedTokenCannotAuthenticate() {
        var builder = new JWTClaimsSet.Builder(); claims().forEach(builder::claim);
        rejected(new PlainJWT(builder.build()).serialize());
    }

    @Test void signingKeyOutageFailsClosed() {
        var unavailable = KeycloakAccessTokens.decoder(ISSUER, "http://127.0.0.1:1/jwks", AUDIENCE);
        assertThrows(JwtException.class, () -> unavailable.decode(token(claims())));
    }
}
