package io.breland.bbagent.server.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.breland.bbagent.generated.bluebubblesclient.api.V1AttachmentApi;
import io.breland.bbagent.generated.bluebubblesclient.api.V1ContactApi;
import io.breland.bbagent.generated.bluebubblesclient.api.V1ICloudApi;
import io.breland.bbagent.generated.bluebubblesclient.api.V1MessageApi;
import io.breland.bbagent.generated.bluebubblesclient.model.AddressEntry;
import io.breland.bbagent.generated.bluebubblesclient.model.ApiResponseFindMyFriendsLocations;
import io.breland.bbagent.generated.bluebubblesclient.model.ApiResponseGetChat;
import io.breland.bbagent.generated.bluebubblesclient.model.ApiV1ContactGet200Response;
import io.breland.bbagent.generated.bluebubblesclient.model.ApiV1MessageQueryPost200Response;
import io.breland.bbagent.generated.bluebubblesclient.model.ApiV1MessageQueryPostRequest;
import io.breland.bbagent.generated.bluebubblesclient.model.Contact;
import io.breland.bbagent.generated.bluebubblesclient.model.FindMyFriendLocation;
import io.breland.bbagent.server.agent.transport.bb.BBHttpClientWrapper;
import io.breland.bbagent.server.agent.transport.bb.BlueBubblesContactIdentity;
import io.breland.bbagent.server.agent.transport.bb.TemporaryAttachment;
import io.breland.bbagent.server.metrics.OperationalMetricsService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.netty.buffer.PooledByteBufAllocator;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.core.io.buffer.NettyDataBufferFactory;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

class BBHttpClientWrapperTest {

  @Test
  void getFindMyLocationRefreshesAndReturnsMatchingUserLocation() {
    V1ICloudApi icloudApi = Mockito.mock(V1ICloudApi.class);
    BBHttpClientWrapper wrapper = wrapper(icloudApi);
    FindMyFriendLocation bob = location("bob@example.com");
    FindMyFriendLocation alice = location("+15555550123");

    when(icloudApi.apiV1IcloudFindmyFriendsRefreshPost("pw"))
        .thenReturn(Mono.just(success(List.of(bob, alice))));

    FindMyFriendLocation result = wrapper.getFindMyLocation("tel:+1 (555) 555-0123");

    assertEquals(alice, result);
    verify(icloudApi).apiV1IcloudFindmyFriendsRefreshPost("pw");
    verify(icloudApi, never()).apiV1IcloudFindmyFriendsGet(anyString());
  }

  @Test
  void getFindMyLocationReturnsNullWhenUserIsMissing() {
    V1ICloudApi icloudApi = Mockito.mock(V1ICloudApi.class);
    BBHttpClientWrapper wrapper = wrapper(icloudApi);

    when(icloudApi.apiV1IcloudFindmyFriendsRefreshPost("pw"))
        .thenReturn(Mono.just(success(List.of(location("bob@example.com")))));

    assertNull(wrapper.getFindMyLocation("alice@example.com"));
  }

  @Test
  void getFindMyLocationCanMatchFallbackEmailAfterRefreshingOnce() {
    V1ICloudApi icloudApi = Mockito.mock(V1ICloudApi.class);
    BBHttpClientWrapper wrapper = wrapper(icloudApi);
    FindMyFriendLocation alice = location("alice@example.com");

    when(icloudApi.apiV1IcloudFindmyFriendsRefreshPost("pw"))
        .thenReturn(Mono.just(success(List.of(alice))));

    FindMyFriendLocation result =
        wrapper.getFindMyLocation(List.of("tel:+1 (555) 555-0123", "mailto:alice@example.com"));

    assertEquals(alice, result);
    verify(icloudApi, times(1)).apiV1IcloudFindmyFriendsRefreshPost("pw");
  }

  @Test
  void getFindMyLocationRequiresSuccessfulBlueBubblesResponse() {
    V1ICloudApi icloudApi = Mockito.mock(V1ICloudApi.class);
    BBHttpClientWrapper wrapper = wrapper(icloudApi);

    when(icloudApi.apiV1IcloudFindmyFriendsRefreshPost("pw"))
        .thenReturn(
            Mono.just(
                ApiResponseFindMyFriendsLocations.builder()
                    .status(500)
                    .message("Failed to fetch Find My friends locations")
                    .data(List.of())
                    .build()));

    assertThrows(IllegalStateException.class, () -> wrapper.getFindMyLocation("alice@example.com"));
  }

  @Test
  void getFindMyLocationRecordsBlueBubblesOperationMetrics() {
    V1ICloudApi icloudApi = Mockito.mock(V1ICloudApi.class);
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    BBHttpClientWrapper wrapper =
        new BBHttpClientWrapper(
            "pw",
            Mockito.mock(V1MessageApi.class),
            Mockito.mock(V1ContactApi.class),
            icloudApi,
            new OperationalMetricsService(registry));

    when(icloudApi.apiV1IcloudFindmyFriendsRefreshPost("pw"))
        .thenReturn(Mono.just(success(List.of(location("alice@example.com")))));

    wrapper.getFindMyLocation("alice@example.com");

    assertEquals(
        1.0,
        registry
            .get("bbagent.bluebubbles.operation.count")
            .tag("operation", "refresh_find_my_locations")
            .tag("outcome", "success")
            .tag("failure_type", "none")
            .counter()
            .count());
    assertEquals(
        1L,
        registry
            .get("bbagent.bluebubbles.operation.duration")
            .tag("operation", "refresh_find_my_locations")
            .tag("outcome", "success")
            .tag("failure_type", "none")
            .timer()
            .count());
  }

  @Test
  void getContactAddressesForReturnsPhoneAndEmailAliasesFromMatchingContact() {
    V1ContactApi contactApi = Mockito.mock(V1ContactApi.class);
    BBHttpClientWrapper wrapper =
        new BBHttpClientWrapper("pw", Mockito.mock(V1MessageApi.class), contactApi);

    when(contactApi.apiV1ContactGet("pw"))
        .thenReturn(
            Mono.just(
                ApiV1ContactGet200Response.builder()
                    .status(200)
                    .message("Successfully fetched contacts")
                    .data(
                        List.of(
                            new Contact()
                                .phoneNumbers(
                                    List.of(new AddressEntry().address("+1 (555) 555-0123")))
                                .emails(List.of(new AddressEntry().address("alice@example.com")))))
                    .build()));

    assertEquals(
        List.of("+1 (555) 555-0123", "alice@example.com"),
        wrapper.getContactAddressesFor("tel:555-555-0123"));
  }

  @Test
  void getContactIdentitiesForQuestionUsesSafeDisplayFallbacksAndAddresses() {
    V1ContactApi contactApi = Mockito.mock(V1ContactApi.class);
    BBHttpClientWrapper wrapper =
        new BBHttpClientWrapper("pw", Mockito.mock(V1MessageApi.class), contactApi);
    when(contactApi.apiV1ContactGet("pw"))
        .thenReturn(
            Mono.just(
                ApiV1ContactGet200Response.builder()
                    .status(200)
                    .message("Successfully fetched contacts")
                    .data(
                        List.of(
                            new Contact()
                                .displayName("  Display Name  ")
                                .nickname("Ignored")
                                .phoneNumbers(List.of(new AddressEntry().address("+15555550199"))),
                            new Contact()
                                .nickname("Nickname")
                                .emails(List.of(new AddressEntry().address("nick@example.com"))),
                            new Contact()
                                .firstName("First")
                                .lastName("Last")
                                .phoneNumbers(List.of(new AddressEntry().address("+15555550200"))),
                            new Contact().displayName("No address")))
                    .build()));

    assertThat(wrapper.getContactIdentitiesForQuestion(Duration.ofSeconds(5)))
        .containsExactly(
            new BlueBubblesContactIdentity("Display Name", List.of("+15555550199")),
            new BlueBubblesContactIdentity("Nickname", List.of("nick@example.com")),
            new BlueBubblesContactIdentity("First Last", List.of("+15555550200")));
  }

  @Test
  void findMyFriendsResponseDeserializesBooleanLocatingFlag() throws Exception {
    String json =
        """
        {
          "status": 200,
          "message": "Successfully refreshed Find My friends locations",
          "data": [
            {
              "handle": "+15555550123",
              "coordinates": [37.33182, -122.03118],
              "long_address": "1 Apple Park Way, Cupertino, CA 95014, United States",
              "short_address": "Apple Park",
              "subtitle": "Apple Park",
              "title": "+15555550123",
              "last_updated": 1777050691000,
              "is_locating_in_progress": false,
              "status": "shallow"
            }
          ]
        }
        """;

    ApiResponseFindMyFriendsLocations response =
        new com.fasterxml.jackson.databind.ObjectMapper()
            .readValue(json, ApiResponseFindMyFriendsLocations.class);

    assertEquals(false, response.getData().getFirst().getIsLocatingInProgress());
  }

  @Test
  void getChatResponseDeserializesAttachmentStyleGroupPhotoGuid() throws Exception {
    String groupPhotoGuid = "at_0_7E65761D-1B84-4FAF-BC17-7F485E7FDEC5";
    String json =
        """
        {
          "status": 200,
          "message": "Successfully fetched chat",
          "data": {
            "guid": "any;+;chat193898160757775814",
            "participants": [],
            "properties": [
              {
                "groupPhotoGuid": "%s"
              }
            ]
          }
        }
        """
            .formatted(groupPhotoGuid);

    ApiResponseGetChat response =
        new com.fasterxml.jackson.databind.ObjectMapper().readValue(json, ApiResponseGetChat.class);

    assertEquals(groupPhotoGuid, response.getData().getProperties().getFirst().getGroupPhotoGuid());
  }

  @Test
  void convertedImageDownloadsUseAFixedWidthWhileGenericFilesRemainUnresized() throws IOException {
    var queries = new java.util.concurrent.CopyOnWriteArrayList<String>();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/api/v1/attachment/fixture/download",
        exchange -> {
          queries.add(
              java.net.URLDecoder.decode(
                  exchange.getRequestURI().getRawQuery(), StandardCharsets.UTF_8));
          byte[] body = new byte[] {1, 2, 3};
          exchange.sendResponseHeaders(200, body.length);
          try (var output = exchange.getResponseBody()) {
            output.write(body);
          }
        });
    server.start();
    try {
      var wrapper =
          new BBHttpClientWrapper(
              "http://127.0.0.1:" + server.getAddress().getPort(),
              "pw",
              5,
              new ObjectMapper(),
              null);
      try (var image = new TemporaryAttachment(wrapper.getImageAttachment("fixture"));
          var file = new TemporaryAttachment(wrapper.getAttachment("fixture"))) {
        assertThat(Files.readAllBytes(image.path())).containsExactly(1, 2, 3);
        assertThat(Files.readAllBytes(file.path())).containsExactly(1, 2, 3);
        assertThat(queries.get(0))
            .contains("original=0", "width=1024", "quality=good")
            .doesNotContain("height=");
        assertThat(queries.get(1))
            .contains("original=0")
            .doesNotContain("width=", "height=", "quality=");
      }
    } finally {
      server.stop(0);
    }
  }

  @Test
  void failedDownloadDeletesItsTemporaryFile(@TempDir Path directory) throws IOException {
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/api/v1/attachment/missing/download",
        exchange -> {
          exchange.sendResponseHeaders(500, -1);
          exchange.close();
        });
    server.start();
    Path path = Files.createFile(directory.resolve("partial.bin"));
    try (var files = Mockito.mockStatic(TemporaryAttachment.class)) {
      files
          .when(() -> TemporaryAttachment.create(anyString(), anyString()))
          .thenReturn(new TemporaryAttachment(path));
      var wrapper =
          new BBHttpClientWrapper(
              "http://127.0.0.1:" + server.getAddress().getPort(),
              "pw",
              5,
              new ObjectMapper(),
              null);

      assertThrows(RuntimeException.class, () -> wrapper.getAttachment("missing"));
      assertThat(path).doesNotExist();
    } finally {
      server.stop(0);
    }
  }

  @Test
  void attachmentDownloadReleasesWrittenBuffers() throws IOException {
    var buffers = new NettyDataBufferFactory(PooledByteBufAllocator.DEFAULT);
    var first = buffers.allocateBuffer(2).write(new byte[] {1, 2});
    var second = buffers.allocateBuffer(1).write((byte) 3);
    var response = Mockito.mock(WebClient.ResponseSpec.class);
    when(response.bodyToFlux(DataBuffer.class)).thenReturn(Flux.just(first, second));

    try (var ignored =
        Mockito.mockConstruction(
            V1AttachmentApi.class,
            (api, context) ->
                when(api.apiV1AttachmentAttachmentGuidDownloadGetWithResponseSpec(
                        "fixture", "pw", null, null, null, 0))
                    .thenReturn(response))) {
      var wrapper =
          new BBHttpClientWrapper("http://127.0.0.1:1", "pw", 5, new ObjectMapper(), null);
      Path downloaded = wrapper.getAttachment("fixture");
      try {
        assertThat(Files.readAllBytes(downloaded)).containsExactly((byte) 1, (byte) 2, (byte) 3);
        assertThat(first.isAllocated()).as("first response buffer").isFalse();
        assertThat(second.isAllocated()).as("second response buffer").isFalse();
      } finally {
        Files.deleteIfExists(downloaded);
      }
    } finally {
      DataBufferUtils.release(first);
      DataBufferUtils.release(second);
    }
  }

  @Test
  void getMessageExplicitlyFetchesAuthenticatedSenderHandleAndAttachmentRelations()
      throws IOException {
    var query = new java.util.concurrent.atomic.AtomicReference<String>();
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    String guid = "304846bb-d158-48bd-9199-3530299fa5ae";
    server.createContext(
        "/api/v1/message/" + guid,
        exchange -> {
          query.set(
              java.net.URLDecoder.decode(
                  exchange.getRequestURI().getRawQuery(), StandardCharsets.UTF_8));
          byte[] response =
              ("{\"status\":200,\"message\":\"Successfully fetched message\",\"data\":{\"guid\":\""
                      + guid
                      + "\",\"handle\":{\"address\":\"+12025550101\",\"service\":\"iMessage\"},\"isFromMe\":false}}")
                  .getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().set("Content-Type", "application/json");
          exchange.sendResponseHeaders(200, response.length);
          try (var output = exchange.getResponseBody()) {
            output.write(response);
          }
        });
    server.start();
    try {
      var wrapper =
          new BBHttpClientWrapper(
              "http://127.0.0.1:" + server.getAddress().getPort(),
              "pw",
              30,
              new ObjectMapper(),
              null);
      var message = wrapper.getMessage(guid);
      assertEquals(
          "+12025550101",
          new ObjectMapper().valueToTree(message.getHandle()).path("address").asText());
      assertThat(query.get()).contains("with=chats,participants,attachment,handle");
    } finally {
      server.stop(0);
    }
  }

  @Test
  void getMessagesInChatAllowsLargeBlueBubblesResponses() throws IOException {
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    String largeText = "x".repeat(300 * 1024);
    byte[] response =
        """
        {"status":200,"message":"ok","data":[{"guid":"message-guid","text":"%s","isFromMe":true}]}
        """
            .formatted(largeText)
            .getBytes(StandardCharsets.UTF_8);
    server.createContext(
        "/api/v1/chat/chat-guid/message",
        exchange -> {
          exchange.getResponseHeaders().set("Content-Type", "application/json");
          exchange.sendResponseHeaders(200, response.length);
          exchange.getResponseBody().write(response);
          exchange.close();
        });
    server.start();

    try {
      BBHttpClientWrapper wrapper =
          new BBHttpClientWrapper(
              "http://127.0.0.1:" + server.getAddress().getPort(),
              "pw",
              30,
              new ObjectMapper(),
              null);

      assertEquals(largeText, wrapper.getMessagesInChat("chat-guid").getFirst().getText());
    } finally {
      server.stop(0);
    }
  }

  @Test
  void getMessagesInChatSupportsBoundedAscendingPagination() throws IOException {
    java.util.concurrent.atomic.AtomicReference<String> query =
        new java.util.concurrent.atomic.AtomicReference<>();
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/api/v1/chat/chat-guid/message",
        exchange -> {
          query.set(exchange.getRequestURI().getRawQuery());
          byte[] response =
              "{\"status\":200,\"message\":\"ok\",\"data\":[]}".getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().set("Content-Type", "application/json");
          exchange.sendResponseHeaders(200, response.length);
          exchange.getResponseBody().write(response);
          exchange.close();
        });
    server.start();
    try {
      BBHttpClientWrapper wrapper =
          new BBHttpClientWrapper(
              "http://127.0.0.1:" + server.getAddress().getPort(),
              "pw",
              30,
              new ObjectMapper(),
              null);

      wrapper.getMessagesInChat(
          "chat-guid",
          Instant.parse("2026-08-07T00:00:00Z"),
          Instant.parse("2026-08-08T00:00:00Z"),
          500,
          500,
          "ASC");

      assertThat(query.get())
          .contains("after=1786060800")
          .contains("before=1786147200")
          .contains("offset=500")
          .contains("limit=500")
          .contains("sort=ASC");
    } finally {
      server.stop(0);
    }
  }

  @Test
  void legacySearchConversationHistoryReturnsNullForBlankChatWithoutSourceAccess() {
    V1MessageApi messageApi = Mockito.mock(V1MessageApi.class);
    BBHttpClientWrapper wrapper =
        new BBHttpClientWrapper("pw", messageApi, Mockito.mock(V1ContactApi.class));

    assertThat(wrapper.searchConversationHistory(" ", "Wordle", null, null)).isNull();

    verifyNoInteractions(messageApi);
  }

  @Test
  void legacySearchConversationHistoryTreatsBlankQueryAsNoTextFilter() {
    V1MessageApi messageApi = Mockito.mock(V1MessageApi.class);
    BBHttpClientWrapper wrapper =
        new BBHttpClientWrapper("pw", messageApi, Mockito.mock(V1ContactApi.class));
    when(messageApi.apiV1MessageQueryPost(Mockito.eq("pw"), Mockito.any()))
        .thenReturn(
            Mono.just(
                ApiV1MessageQueryPost200Response.builder()
                    .status(200)
                    .message("Successfully queried messages")
                    .data(List.of())
                    .build()));

    wrapper.searchConversationHistory("group-guid", " ", null, null);

    ArgumentCaptor<ApiV1MessageQueryPostRequest> requestCaptor =
        ArgumentCaptor.forClass(ApiV1MessageQueryPostRequest.class);
    verify(messageApi).apiV1MessageQueryPost(Mockito.eq("pw"), requestCaptor.capture());
    ApiV1MessageQueryPostRequest request = requestCaptor.getValue();
    assertThat(request.getChatGuid()).isEqualTo("group-guid");
    assertThat(request.getWhere()).isEmpty();
    assertThat(request.getLimit()).isEqualTo(20);
    assertThat(request.getOffset()).isZero();
  }

  private static BBHttpClientWrapper wrapper(V1ICloudApi icloudApi) {
    return new BBHttpClientWrapper(
        "pw", Mockito.mock(V1MessageApi.class), Mockito.mock(V1ContactApi.class), icloudApi);
  }

  private static ApiResponseFindMyFriendsLocations success(List<FindMyFriendLocation> locations) {
    return ApiResponseFindMyFriendsLocations.builder()
        .status(200)
        .message("Successfully refreshed Find My friends locations")
        .data(locations)
        .build();
  }

  private static FindMyFriendLocation location(String handle) {
    return FindMyFriendLocation.builder()
        .handle(handle)
        .coordinates(List.of(37.33182, -122.03118))
        .longAddress("1 Apple Park Way, Cupertino, CA 95014, United States")
        .shortAddress("Apple Park")
        .subtitle("Apple Park")
        .title(handle)
        .lastUpdated(1777050691000L)
        .isLocatingInProgress(false)
        .status(FindMyFriendLocation.StatusEnum.SHALLOW)
        .build();
  }
}
