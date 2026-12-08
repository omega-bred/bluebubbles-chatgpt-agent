package io.breland.bbagent.server.agent.tools.memory;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

/** Hindsight v0.10 document API. Bank IDs are supplied only by application authorization. */
@Component
@Slf4j
public class HindsightClient {
  private static final String BANK = "/v1/default/banks/{bank}";
  private static final String DOCUMENT = BANK + "/documents/{document}";
  private static final String MEMORIES = BANK + "/memories";
  private static final List<String> RECALL_TYPES = List.of("world", "experience");
  private static final String UNAVAILABLE = "unavailable";
  private static final String RETENTION =
      " Retain only durable context, meaningful changes, shared constraints and actionable commitments with concrete future usefulness. Omit routine updates, isolated observations and repeated details without lasting consequences. Truth and repetition alone do not justify retention. Preserve uncertainty. Retaining no facts is a successful outcome.";
  private static final ObjectMapper JSON = new ObjectMapper();
  private final WebClient client;
  private final boolean configured;
  private final Duration timeout;
  private final int recallTokens;

  public record RecalledMemory(String documentId, String text, String contentHash) {}

  private record BankConfiguration(
      @JsonProperty("retain_mission") String retainMission,
      @JsonProperty("observations_mission") String observationsMission,
      @JsonProperty("retain_extraction_mode") String retainExtractionMode) {}

  private record RetainRequest(
      boolean async, @JsonProperty("operation_id") String operationId, List<Document> items) {}

  private record Document(
      @JsonProperty("document_id") String documentId,
      String content,
      String timestamp,
      @JsonProperty("update_mode") String updateMode,
      Metadata metadata) {}

  private record Metadata(String source, @JsonProperty("content_hash") String contentHash) {}

  private record RecallRequest(
      String query, List<String> types, String budget, @JsonProperty("max_tokens") int maxTokens) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  private record RetainResponse(
      boolean success, @JsonProperty("operation_id") String operationId) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  private record OperationStatus(String status) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  private record RecallResponse(List<JsonNode> results) {}

  public HindsightClient(
      @Value("${hindsight.enabled:false}") boolean enabled,
      @Value("${hindsight.base-url:}") String baseUrl,
      @Value("${hindsight.api-key:}") String apiKey,
      @Value("${hindsight.request-timeout:PT10S}") Duration timeout,
      @Value("${hindsight.recall-max-tokens:4096}") int recallTokens) {
    this.configured = enabled && StringUtils.isNotBlank(baseUrl);
    this.timeout = Duration.ofMillis(Math.clamp(timeout.toMillis(), 1000, 15000));
    this.recallTokens = Math.clamp(recallTokens, 256, 16384);
    WebClient.Builder builder = WebClient.builder().baseUrl(StringUtils.defaultString(baseUrl));
    if (StringUtils.isNotBlank(apiKey))
      builder.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey);
    client = builder.build();
  }

  public boolean isConfigured() {
    return configured;
  }

  public boolean configureBank(String bankId, boolean group) {
    if (!configured) return false;
    String mission =
        (group
                ? "Remember shared group context. Do not infer an individual's preferences as collective facts."
                : "Remember useful context about this account, without inventing preferences or consent.")
            + RETENTION;
    try {
      client
          .put()
          .uri(BANK, bankId)
          .bodyValue(new BankConfiguration(mission, mission, "concise"))
          .retrieve()
          .toBodilessEntity()
          .block(timeout);
      return true;
    } catch (RuntimeException e) {
      report("configure", e);
      return false;
    }
  }

  public boolean retain(
      String bankId,
      String documentId,
      String operationId,
      String text,
      String hash,
      Instant occurredAt) {
    if (!configured) return false;
    try {
      var item =
          new Document(
              Objects.requireNonNull(documentId),
              Objects.requireNonNull(text),
              occurredAt.toString(),
              "replace",
              new Metadata("bluechat", Objects.requireNonNull(hash)));
      var request = new RetainRequest(true, Objects.requireNonNull(operationId), List.of(item));
      var response =
          read(client.post().uri(MEMORIES, bankId).bodyValue(request), RetainResponse.class);
      return response != null && response.success() && operationId.equals(response.operationId());
    } catch (RuntimeException e) {
      report("retain", e);
      return false;
    }
  }

  public String operationStatus(String bankId, String operationId) {
    if (!configured) return UNAVAILABLE;
    try {
      var response =
          read(
              client.get().uri(BANK + "/operations/{operation}", bankId, operationId),
              OperationStatus.class);
      return response == null
          ? UNAVAILABLE
          : Objects.requireNonNullElse(response.status(), UNAVAILABLE);
    } catch (WebClientResponseException.NotFound e) {
      return "not_found";
    } catch (RuntimeException e) {
      report("status", e);
      return UNAVAILABLE;
    }
  }

  public List<RecalledMemory> recall(String bankId, String query) {
    if (!configured || StringUtils.isBlank(query)) return List.of();
    try {
      var request = new RecallRequest(query, RECALL_TYPES, "mid", recallTokens);
      var response =
          read(
              client.post().uri(MEMORIES + "/recall", bankId).bodyValue(request),
              RecallResponse.class);
      if (response == null || response.results() == null) return List.of();
      // Ignore individual malformed facts without losing the other eligible results.
      List<RecalledMemory> results = new ArrayList<>();
      for (JsonNode item : response.results()) {
        if (item == null || !RECALL_TYPES.contains(item.path("type").asText())) continue;
        String id = item.path("document_id").asText(null);
        String text = item.path("text").asText(null);
        String hash = item.at("/metadata/content_hash").asText(null);
        if (StringUtils.isNoneBlank(id, text, hash))
          results.add(new RecalledMemory(id, text, hash));
      }
      return List.copyOf(results);
    } catch (WebClientResponseException.NotFound e) {
      return List.of();
    } catch (RuntimeException e) {
      report("recall", e);
      return List.of();
    }
  }

  public boolean deleteDocument(String bankId, String documentId) {
    if (!configured) return false;
    try {
      client
          .delete()
          .uri(DOCUMENT, bankId, documentId)
          .retrieve()
          .toBodilessEntity()
          .block(timeout);
      // Verify the source document is gone before acknowledging deletion.
      client.get().uri(DOCUMENT, bankId, documentId).retrieve().toBodilessEntity().block(timeout);
      return false;
    } catch (WebClientResponseException.NotFound e) {
      return true;
    } catch (RuntimeException e) {
      report("delete", e);
      return false;
    }
  }

  private <T> T read(WebClient.RequestHeadersSpec<?> request, Class<T> type) {
    String body = request.retrieve().bodyToMono(String.class).block(timeout);
    if (body == null) return null;
    try {
      return JSON.readValue(body, type);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Invalid Hindsight JSON response");
    }
  }

  private void report(String operation, RuntimeException e) {
    // Exception messages/bodies can contain source content or credentials.
    log.warn(
        "Hindsight {} failed ({})",
        operation,
        e instanceof WebClientResponseException response
            ? response.getStatusCode().value()
            : e.getClass().getSimpleName());
  }
}
