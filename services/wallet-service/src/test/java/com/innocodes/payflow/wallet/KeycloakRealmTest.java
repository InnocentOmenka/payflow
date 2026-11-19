package com.innocodes.payflow.wallet;

import static org.junit.jupiter.api.Assertions.*;

import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.json.JsonMapper;

/** Real disposable Keycloak; no access to the existing PayFlow realm or users. */
@Testcontainers
class KeycloakRealmTest {
  @Container
  static GenericContainer<?> identity =
      new GenericContainer<>("quay.io/keycloak/keycloak:26.8.2")
          .withEnv("KC_BOOTSTRAP_ADMIN_USERNAME", "fixture-admin")
          .withEnv("KC_BOOTSTRAP_ADMIN_PASSWORD", "fixture-admin-not-real")
          .withEnv("JAVA_OPTS_KC_HEAP", "-Xms128m -Xmx256m")
          .withCopyFileToContainer(
              MountableFile.forHostPath(
                  Path.of("../../infra/keycloak/payflow2-realm.json").toAbsolutePath()),
              "/opt/keycloak/data/import/payflow2.json")
          .withCommand("start-dev", "--import-realm")
          .withExposedPorts(8080)
          .waitingFor(
              Wait.forHttp("/realms/payflow2/.well-known/openid-configuration").forStatusCode(200))
          .withStartupTimeout(Duration.ofMinutes(2));

  final JsonMapper json = JsonMapper.builder().build();

  @Test
  void actualRealmSupportsPkceJwtAudienceCustomerRoleAndDisablesPasswordGrant() throws Exception {
    String base = "http://" + identity.getHost() + ":" + identity.getMappedPort(8080);
    var http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    var discovery =
        http.send(
            HttpRequest.newBuilder(
                    URI.create(base + "/realms/payflow2/.well-known/openid-configuration"))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(200, discovery.statusCode());
    var metadata = json.readTree(discovery.body());
    assertEquals(base + "/realms/payflow2", metadata.path("issuer").asText());
    var adminResponse =
        form(
            http,
            base + "/realms/master/protocol/openid-connect/token",
            Map.of(
                "client_id",
                "admin-cli",
                "grant_type",
                "password",
                "username",
                "fixture-admin",
                "password",
                "fixture-admin-not-real"));
    assertEquals(200, adminResponse.statusCode());
    String admin = json.readTree(adminResponse.body()).path("access_token").asText();
    String user =
        json.writeValueAsString(
            Map.of(
                "username",
                "fixture@example.test",
                "email",
                "fixture@example.test",
                "firstName",
                "Wallet",
                "lastName",
                "Fixture",
                "enabled",
                true,
                "credentials",
                List.of(
                    Map.of(
                        "type",
                        "password",
                        "value",
                        "fixture-password-not-real",
                        "temporary",
                        false))));
    var created =
        http.send(
            HttpRequest.newBuilder(URI.create(base + "/admin/realms/payflow2/users"))
                .header("Authorization", "Bearer " + admin)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(user))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(201, created.statusCode());
    String verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[48]);
    String challenge =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(
                MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
    String redirect = "http://localhost:5173/callback";
    String query =
        encoded(
            Map.of(
                "client_id",
                "payflow-wallet-portal",
                "redirect_uri",
                redirect,
                "response_type",
                "code",
                "scope",
                "openid profile email",
                "code_challenge",
                challenge,
                "code_challenge_method",
                "S256"));
    var login =
        http.send(
            HttpRequest.newBuilder(
                    URI.create(base + "/realms/payflow2/protocol/openid-connect/auth?" + query))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
    if (login.statusCode() != 200) {
      String target = login.headers().firstValue("Location").orElse("");
      String error =
          target.contains("error=")
              ? Arrays.stream(URI.create(target).getRawQuery().split("&"))
                  .filter(v -> v.startsWith("error="))
                  .findFirst()
                  .orElse("unknown")
              : "unexpected redirect";
      fail("OIDC authorization failed: " + error);
    }
    var tag = Pattern.compile("<form[^>]*id=\"kc-form-login\"[^>]*>").matcher(login.body());
    assertTrue(tag.find());
    var action = Pattern.compile("action=\"([^\"]+)\"").matcher(tag.group());
    assertTrue(action.find());
    String cookies =
        login.headers().allValues("Set-Cookie").stream()
            .map(c -> c.split(";", 2)[0])
            .collect(java.util.stream.Collectors.joining("; "));
    var authenticated =
        http.send(
            HttpRequest.newBuilder(URI.create(action.group(1).replace("&amp;", "&")))
                .header("Cookie", cookies)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(
                    HttpRequest.BodyPublishers.ofString(
                        encoded(
                            Map.of(
                                "username",
                                "fixture@example.test",
                                "password",
                                "fixture-password-not-real"))))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    if (authenticated.statusCode() != 302) {
      var message =
          Pattern.compile(
                  "<(?:p|span|h1)[^>]*(?:class=\"[^\"]*(?:instruction|alert|error)[^\"]*\"|id=\"kc-page-title\")[^>]*>(.*?)</(?:p|span|h1)>",
                  Pattern.DOTALL)
              .matcher(authenticated.body());
      fail(
          "Keycloak login status="
              + authenticated.statusCode()
              + " reason="
              + (message.find()
                  ? message.group(1).replaceAll("<[^>]+>", "").trim()
                  : "no public reason"));
    }
    String location = authenticated.headers().firstValue("Location").orElseThrow();
    String code =
        Arrays.stream(URI.create(location).getRawQuery().split("&"))
            .filter(s -> s.startsWith("code="))
            .map(s -> URLDecoder.decode(s.substring(5), StandardCharsets.UTF_8))
            .findFirst()
            .orElseThrow();
    var tokens =
        form(
            http,
            base + "/realms/payflow2/protocol/openid-connect/token",
            Map.of(
                "client_id",
                "payflow-wallet-portal",
                "grant_type",
                "authorization_code",
                "code",
                code,
                "redirect_uri",
                redirect,
                "code_verifier",
                verifier));
    assertEquals(200, tokens.statusCode());
    String token = json.readTree(tokens.body()).path("access_token").asText();
    var claims =
        json.readTree(
            Base64.getUrlDecoder()
                .decode(token.substring(token.indexOf('.') + 1, token.lastIndexOf('.'))));
    assertTrue(claims.path("aud").toString().contains("payflow-wallet-api"));
    assertTrue(claims.path("realm_access").path("roles").toString().contains("CUSTOMER"));
    assertEquals("payflow-wallet-portal", claims.path("azp").asText());
    assertEquals(
        "payflow-wallet-portal",
        com.innocodes.payflow.security.KeycloakAccessTokens.decoder(
                base + "/realms/payflow2", metadata.path("jwks_uri").asText(), "payflow-wallet-api")
            .decode(token)
            .getClaimAsString("azp"));
    var clients =
        http.send(
            HttpRequest.newBuilder(
                    URI.create(
                        base + "/admin/realms/payflow2/clients?clientId=payflow-observability"))
                .header("Authorization", "Bearer " + admin)
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(200, clients.statusCode());
    String clientId = json.readTree(clients.body()).get(0).path("id").asText();
    var secretResponse =
        http.send(
            HttpRequest.newBuilder(
                    URI.create(
                        base + "/admin/realms/payflow2/clients/" + clientId + "/client-secret"))
                .header("Authorization", "Bearer " + admin)
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(200, secretResponse.statusCode());
    String clientSecret = json.readTree(secretResponse.body()).path("value").asText();
    assertFalse(clientSecret.isBlank());
    var machine =
        form(
            http,
            base + "/realms/payflow2/protocol/openid-connect/token",
            Map.of(
                "grant_type",
                "client_credentials",
                "client_id",
                "payflow-observability",
                "client_secret",
                clientSecret));
    assertEquals(200, machine.statusCode());
    var machineJwt =
        com.innocodes.payflow.security.KeycloakAccessTokens.decoder(
                base + "/realms/payflow2", metadata.path("jwks_uri").asText(), "payflow-wallet-api")
            .decode(json.readTree(machine.body()).path("access_token").asText());
    assertTrue(
        Arrays.asList(machineJwt.getClaimAsString("scope").split(" ")).contains("metrics.read"));
    assertEquals("payflow-observability", machineJwt.getClaimAsString("azp"));
    var denied =
        form(
            http,
            base + "/realms/payflow2/protocol/openid-connect/token",
            Map.of(
                "client_id",
                "payflow-wallet-portal",
                "grant_type",
                "password",
                "username",
                "fixture@example.test",
                "password",
                "fixture-password-not-real"));
    assertTrue(denied.statusCode() >= 400);
  }

  static String encoded(Map<String, String> fields) {
    return fields.entrySet().stream()
        .map(
            e ->
                URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8)
                    + "="
                    + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
        .collect(java.util.stream.Collectors.joining("&"));
  }

  static HttpResponse<String> form(HttpClient http, String url, Map<String, String> fields)
      throws Exception {
    return http.send(
        HttpRequest.newBuilder(URI.create(url))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(encoded(fields)))
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }
}
