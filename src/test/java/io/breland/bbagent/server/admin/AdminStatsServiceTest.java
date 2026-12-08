package io.breland.bbagent.server.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.breland.bbagent.generated.model.AdminBucketModelStats;
import io.breland.bbagent.generated.model.AdminStatsPeriod.BucketSizeEnum;
import io.breland.bbagent.generated.model.AdminStatsResponse;
import io.breland.bbagent.server.agent.IncomingMessage;
import io.breland.bbagent.server.agent.account.AgentAccountResolver;
import io.breland.bbagent.server.agent.canary.AgentCanaryService;
import io.breland.bbagent.server.agent.model_picker.ModelAccessService;
import io.breland.bbagent.server.agent.persistence.account.AgentAccountRepository;
import io.breland.bbagent.server.agent.persistence.metrics.AgentMessageMetricEntity;
import io.breland.bbagent.server.agent.persistence.metrics.AgentMessageMetricRepository;
import io.breland.bbagent.server.agent.persistence.metrics.AgentToolMetricRepository;
import io.breland.bbagent.server.metrics.AgentToolMetricEvent;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.apache.commons.codec.digest.DigestUtils;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Transactional
class AdminStatsServiceTest {
  @Autowired private AdminStatsService adminStatsService;
  @Autowired private AgentMessageMetricRepository metricRepository;
  @Autowired private AgentToolMetricRepository toolMetricRepository;
  @Autowired private AgentAccountResolver accountResolver;
  @Autowired private AgentAccountRepository accountRepository;
  @Autowired private io.breland.bbagent.server.agent.profile.AgentProfileService profileService;

  @Test
  void recordsAcceptedMessagesAndSummarizesByModelAndUser() {
    metricRepository.deleteAll();
    toolMetricRepository.deleteAll();
    Instant now = Instant.now();
    var alice =
        accountResolver
            .resolveOrCreate(IncomingMessage.TRANSPORT_BLUEBUBBLES, "Alice")
            .orElseThrow()
            .account();
    alice.setPremium(true);
    accountRepository.save(alice);

    adminStatsService.recordAcceptedMessage(incomingMessage("chat-1", "msg-1", "Alice"));
    adminStatsService.recordAcceptedMessage(incomingMessage("chat-1", "msg-2", "Alice"));
    adminStatsService.recordAcceptedMessage(incomingMessage("chat-2", "msg-3", "Bob"));

    AdminStatsResponse stats =
        adminStatsService.getStatistics(now.minusSeconds(60), now.plusSeconds(60));

    assertEquals(3L, stats.getTotalMessages());
    assertEquals(2L, stats.getActiveUsers());
    assertEquals(2, stats.getSenders().size());
    assertEquals(2L, stats.getSenders().get(0).getMessageCount());
    assertEquals(2.0 / 3.0, stats.getSenders().get(0).getPercentage(), 0.0001);
    String aliceHash = DigestUtils.sha256Hex(alice.getAccountId());
    assertEquals(aliceHash, stats.getSenders().getFirst().getAccountKeyHash());
    assertEquals(aliceHash.substring(0, 12), stats.getSenders().getFirst().getAccountBucket());
    assertFalse(stats.getSenders().get(0).getModels().isEmpty());
    assertTrue(
        stats.getModels().stream()
            .anyMatch(
                model -> ModelAccessService.PREMIUM_MODEL_LABEL.equals(model.getModelLabel())));
    assertTrue(
        stats.getModels().stream()
            .anyMatch(
                model -> ModelAccessService.STANDARD_MODEL_LABEL.equals(model.getModelLabel())));
    assertEquals(
        3L, stats.getTimeline().stream().mapToLong(bucket -> bucket.getMessageCount()).sum());
  }

  @Test
  void usesUtcBoundariesIncludingEmptyDaysBeyondTheHourlyWindow() {
    Instant from = Instant.parse("2026-09-24T12:30:00Z");
    Instant cutoff = from.plus(java.time.Duration.ofDays(2));
    assertEquals(
        BucketSizeEnum.HOUR,
        adminStatsService.getStatistics(from, cutoff).getPeriod().getBucketSize());
    AdminStatsResponse daily = adminStatsService.getStatistics(from, cutoff.plusSeconds(1));
    assertEquals(BucketSizeEnum.DAY, daily.getPeriod().getBucketSize());
    assertEquals(3, daily.getTimeline().size());
    assertEquals(
        Instant.parse("2026-09-24T00:00:00Z"),
        daily.getTimeline().getFirst().getBucketStart().toInstant());
    assertEquals(
        Instant.parse("2026-09-27T00:00:00Z"),
        daily.getTimeline().getLast().getBucketEnd().toInstant());
  }

  @Test
  void senderAndTimelineModelsPreserveLabelsAndDescendingCounts() {
    metricRepository.deleteAll();
    toolMetricRepository.deleteAll();
    Instant from = Instant.parse("2026-09-24T10:00:00Z");
    for (String label :
        List.of("Other", "Original", "Renamed", "Original", "Renamed", "Original")) {
      metricRepository.save(
          new AgentMessageMetricEntity(
              UUID.randomUUID().toString(),
              from.plusSeconds(30),
              IncomingMessage.TRANSPORT_BLUEBUBBLES,
              null,
              null,
              "sender-hash",
              label.equals("Other") ? "other" : "shared",
              label,
              "responses-model",
              false,
              "CADENCE",
              from));
    }

    AdminStatsResponse stats = adminStatsService.getStatistics(from, from.plusSeconds(7200));
    List<AdminBucketModelStats> expected =
        List.of(
            new AdminBucketModelStats().modelKey("shared").modelLabel("Original").messageCount(3L),
            new AdminBucketModelStats().modelKey("shared").modelLabel("Renamed").messageCount(2L),
            new AdminBucketModelStats().modelKey("other").modelLabel("Other").messageCount(1L));

    assertEquals(1, stats.getSenders().size());
    assertEquals(expected, stats.getSenders().getFirst().getModels());
    assertEquals(2, stats.getTimeline().size());
    assertEquals(expected, stats.getTimeline().getFirst().getModels());
    assertTrue(stats.getTimeline().get(1).getModels().isEmpty());
  }

  @Test
  void limitsSenderStatsToTopTenByVolume() {
    metricRepository.deleteAll();
    toolMetricRepository.deleteAll();
    Instant now = Instant.now();

    for (int senderIndex = 0; senderIndex < 12; senderIndex++) {
      int messageCount = senderIndex == 11 ? 3 : 1;
      for (int messageIndex = 0; messageIndex < messageCount; messageIndex++) {
        adminStatsService.recordAcceptedMessage(
            incomingMessage(
                "chat-" + senderIndex,
                "msg-" + senderIndex + "-" + messageIndex,
                "Sender " + senderIndex));
      }
    }

    AdminStatsResponse stats =
        adminStatsService.getStatistics(now.minusSeconds(60), now.plusSeconds(60));

    assertEquals(10, stats.getSenders().size());
    assertEquals(3L, stats.getSenders().get(0).getMessageCount());
  }

  @Test
  void recordsToolCallsAndSummarizesByToolAndAccountType() {
    metricRepository.deleteAll();
    toolMetricRepository.deleteAll();
    Instant now = Instant.now();
    var alice =
        accountResolver
            .resolveOrCreate(IncomingMessage.TRANSPORT_BLUEBUBBLES, "Alice")
            .orElseThrow()
            .account();
    alice.setPremium(true);
    accountRepository.save(alice);

    adminStatsService.recordToolCall(
        new AgentToolMetricEvent(
            incomingMessage("chat-1", "msg-1", "Alice"),
            "send_text",
            "bluebubbles",
            true,
            null,
            25L));
    adminStatsService.recordToolCall(
        new AgentToolMetricEvent(
            incomingMessage("chat-1", "msg-2", "Alice"),
            "list_calendar_events",
            "google_calendar",
            false,
            "tool_error",
            50L));
    adminStatsService.recordToolCall(
        new AgentToolMetricEvent(
            incomingMessage("chat-2", "msg-3", "Bob"),
            "send_text",
            "bluebubbles",
            true,
            null,
            75L));

    AdminStatsResponse stats =
        adminStatsService.getStatistics(now.minusSeconds(60), now.plusSeconds(60));

    assertEquals(3L, stats.getTotalToolCalls());
    assertEquals(2L, stats.getSuccessfulToolCalls());
    assertEquals(1L, stats.getFailedToolCalls());
    assertEquals(2.0 / 3.0, stats.getToolSuccessRate(), 0.0001);
    assertEquals("send_text", stats.getTools().get(0).getToolName());
    assertEquals(2L, stats.getTools().get(0).getCallCount());
    assertEquals(1.0, stats.getTools().get(0).getSuccessRate(), 0.0001);
    assertTrue(
        stats.getToolAccountTypes().stream()
            .anyMatch(
                accountType ->
                    Boolean.TRUE.equals(accountType.getIsPremium())
                        && accountType.getCallCount() == 2L
                        && accountType.getFailedCalls() == 1L));
    assertTrue(
        stats.getToolAccountTypes().stream()
            .anyMatch(
                accountType ->
                    !Boolean.TRUE.equals(accountType.getIsPremium())
                        && accountType.getCallCount() == 1L
                        && accountType.getSuccessfulCalls() == 1L));
  }

  @Test
  void skipsCanaryAccountsForNormalMessageAndToolMetrics() {
    metricRepository.deleteAll();
    toolMetricRepository.deleteAll();
    Instant now = Instant.now();
    IncomingMessage canary = lxmfCanaryMessage("msg-canary-1", AgentCanaryService.DEFAULT_MARKER);
    profileService.resolveOrCreateAccount(canary).orElseThrow();

    adminStatsService.recordAcceptedMessage(canary);
    adminStatsService.recordToolCall(
        new AgentToolMetricEvent(canary, "send_text", "lxmf", true, null, 10L));

    AdminStatsResponse stats =
        adminStatsService.getStatistics(now.minusSeconds(60), now.plusSeconds(60));
    assertEquals(0L, stats.getTotalMessages());
    assertEquals(0L, stats.getTotalToolCalls());
  }

  private IncomingMessage incomingMessage(String chatGuid, String messageGuid, String sender) {
    return new IncomingMessage(
        chatGuid,
        messageGuid,
        null,
        "hello",
        false,
        "iMessage",
        sender,
        false,
        Instant.now(),
        List.of(),
        false);
  }

  private IncomingMessage lxmfCanaryMessage(String messageGuid, String text) {
    return new IncomingMessage(
        IncomingMessage.TRANSPORT_LXMF,
        IncomingMessage.transportPrefix(IncomingMessage.TRANSPORT_LXMF, "aabbccdd"),
        messageGuid,
        null,
        text,
        false,
        "LXMF",
        "aabbccdd",
        false,
        Instant.now(),
        List.of(),
        false);
  }
}
