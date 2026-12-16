package com.innocodes.payflow.wallet.assistant;

import com.innocodes.payflow.wallet.customer.application.CustomerService;
import com.innocodes.payflow.wallet.shared.domain.DomainFailure;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * Customer-facing assistant façade. Java owns the agent loop: it sends the turn to the private
 * Python service, runs any requested tool as the authenticated customer, and repeats until the
 * model answers. Python never sees customer credentials and never reads the database.
 */
@Service
public class AssistantService {
  private static final Logger LOG = LoggerFactory.getLogger(AssistantService.class);
  /** Upper bound on model calls per question; Python additionally withdraws tools after 3 rounds. */
  static final int MAX_CALLS = 5;

  public record Turn(String role, String content) {}

  final CustomerService customers;
  final AssistantTools tools;
  final JsonMapper json = JsonMapper.builder().build();
  final HttpClient http =
      HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(2))
          // Plain HTTP/1.1: the default HTTP/2 client sends an h2c upgrade the AI service refuses.
          .version(HttpClient.Version.HTTP_1_1)
          .followRedirects(HttpClient.Redirect.NEVER)
          .build();
  final String url, token;

  public AssistantService(
      CustomerService customers,
      AssistantTools tools,
      @Value("${payflow.assistant.url:}") String url,
      @Value("${payflow.assistant.service-token:}") String token) {
    this.customers = customers;
    this.tools = tools;
    this.url = url.isBlank() ? "" : url.replaceAll("/+$", "") + "/api/v1/assistant/turn";
    this.token = token;
  }

  public Map<String, Object> ask(Jwt customer, String message, List<Turn> history) {
    customers.id(customer, true); // registered, active customers only
    if (url.isEmpty() || token.isEmpty()) throw unavailable();
    var messages = new ArrayList<Map<String, Object>>();
    for (int i = 0; i < history.size(); i++) {
      if (!history.get(i).role().equals(i % 2 == 0 ? "user" : "assistant"))
        throw new DomainFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
      messages.add(Map.of("role", history.get(i).role(), "content", history.get(i).content()));
    }
    messages.add(Map.of("role", "user", "content", message));

    var toolsUsed = new ArrayList<String>();
    for (int call = 0; call < MAX_CALLS; call++) {
      Map<String, Object> step = turn(messages);
      if ("answer".equals(step.get("type")) && step.get("answer") instanceof String answer) {
        LOG.info("assistant answered calls={} tools={}", call + 1, toolsUsed);
        return Map.of("answer", answer, "citations", step.getOrDefault("citations", List.of()));
      }
      if (!(step.get("tool_calls") instanceof List<?> calls) || calls.isEmpty()) throw unavailable();
      messages.add(Map.of("role", "assistant", "tool_calls", calls));
      for (Object item : calls) {
        if (!(item instanceof Map<?, ?> c)
            || !(c.get("id") instanceof String id)
            || !(c.get("name") instanceof String name)
            || !(c.get("arguments") instanceof Map<?, ?> args)) throw unavailable();
        @SuppressWarnings("unchecked")
        String result = tools.run(customer, name, (Map<String, Object>) args);
        toolsUsed.add(name);
        messages.add(Map.of("role", "tool", "tool_call_id", id, "content", result));
      }
    }
    LOG.warn("assistant stopped at call limit tools={}", toolsUsed);
    throw unavailable();
  }

  @SuppressWarnings("unchecked")
  Map<String, Object> turn(List<Map<String, Object>> messages) {
    var request =
        HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/json")
            .header("X-Service-Token", token)
            .header("X-Correlation-ID", Objects.toString(MDC.get("correlationId"), ""))
            .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("messages", messages))))
            .build();
    try {
      var response = http.send(request, HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() != 200) {
        LOG.warn("assistant upstream status={}", response.statusCode());
        throw unavailable();
      }
      return json.readValue(response.body(), Map.class);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw unavailable();
    } catch (java.io.IOException | tools.jackson.core.JacksonException e) {
      LOG.warn("assistant upstream unavailable type={}", e.getClass().getSimpleName());
      throw unavailable();
    }
  }

  static DomainFailure unavailable() {
    return new DomainFailure(HttpStatus.SERVICE_UNAVAILABLE, "ASSISTANT_UNAVAILABLE");
  }
}
