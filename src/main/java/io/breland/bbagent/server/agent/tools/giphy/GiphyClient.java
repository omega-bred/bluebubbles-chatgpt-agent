package io.breland.bbagent.server.agent.tools.giphy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.breland.bbagent.server.config.Jackson2WebClientConfigurer;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import org.springframework.web.util.UriBuilder;
import reactor.core.publisher.Mono;

@Component
@Slf4j
public class GiphyClient {
  private static final Duration API_TIMEOUT = Duration.ofSeconds(10);
  private static final Duration DOWNLOAD_TIMEOUT = Duration.ofSeconds(20);
  private static final int MAX_RESULTS = 25;
  private static final int MAX_IN_MEMORY_BYTES = 20 * 1024 * 1024;

  private final String apiKey;
  private final WebClient webClient;

  public record GiphyGif(String id, String title, String url, String stillUrl) {}

  public GiphyClient(
      @Value("${giphy.apiKey:}") String apiKey,
      @Value("${giphy.baseUrl:https://api.giphy.com/v1}") String baseUrl,
      ObjectMapper objectMapper,
      WebClient.Builder builder) {
    this.apiKey = apiKey;
    this.webClient =
        Jackson2WebClientConfigurer.configure(builder.clone(), objectMapper)
            .baseUrl(baseUrl)
            .codecs(configurer -> configurer.defaultCodecs().maxInMemorySize(MAX_IN_MEMORY_BYTES))
            .build();
  }

  public List<GiphyGif> searchGifs(String query, int limit, String rating, String lang) {
    if (StringUtils.isBlank(apiKey)) {
      log.warn("Giphy API key not configured");
      return List.of();
    }
    if (StringUtils.isBlank(query)) {
      return List.of();
    }
    try {
      JsonNode response =
          webClient
              .get()
              .uri(uri -> buildSearchUri(uri, query, limit, rating, lang))
              .accept(MediaType.APPLICATION_JSON)
              .retrieve()
              .bodyToMono(JsonNode.class)
              .onErrorResume(WebClientResponseException.class, err -> Mono.empty())
              .block(API_TIMEOUT);
      return parseGifs(response);
    } catch (Exception e) {
      log.warn("Giphy search failed: {}", e.getClass().getSimpleName());
      return List.of();
    }
  }

  public Optional<byte[]> downloadGifBytes(String url) {
    if (StringUtils.isBlank(url)) {
      return Optional.empty();
    }
    try {
      return webClient
          .get()
          .uri(url)
          .accept(MediaType.ALL)
          .retrieve()
          .bodyToMono(byte[].class)
          .blockOptional(DOWNLOAD_TIMEOUT)
          .filter(bytes -> bytes.length > 0);
    } catch (Exception e) {
      log.warn("Giphy download failed: {}", e.getClass().getSimpleName());
      return Optional.empty();
    }
  }

  private URI buildSearchUri(UriBuilder uri, String query, int limit, String rating, String lang) {
    return uri.path("/gifs/search")
        .queryParam("api_key", apiKey)
        .queryParam("q", query)
        .queryParam("limit", Math.clamp(limit, 1, MAX_RESULTS))
        .queryParam("offset", 0)
        .queryParam("bundle", "messaging_non_clips")
        .queryParamIfPresent("rating", Optional.ofNullable(rating).filter(StringUtils::isNotBlank))
        .queryParam("lang", StringUtils.defaultIfBlank(lang, "en"))
        .build();
  }

  private static List<GiphyGif> parseGifs(JsonNode response) {
    if (response == null || !response.path("data").isArray()) return List.of();
    List<GiphyGif> results = new ArrayList<>();
    for (JsonNode item : response.path("data")) {
      String id = item.path("id").asText(null);
      String title = item.path("title").asText("");
      JsonNode images = item.path("images");
      String url = preferredImageUrl(images, "original", "fixed_width");
      if (StringUtils.isBlank(url)) {
        continue;
      }
      String stillUrl = preferredImageUrl(images, "fixed_width_still", "downsized_still");
      results.add(new GiphyGif(id, title, url, stillUrl));
    }
    return results;
  }

  private static String preferredImageUrl(JsonNode images, String preferred, String fallback) {
    String url = images.path(preferred).path("url").asText(null);
    return StringUtils.isBlank(url) && images.hasNonNull(fallback)
        ? images.path(fallback).path("url").asText(null)
        : url;
  }
}
