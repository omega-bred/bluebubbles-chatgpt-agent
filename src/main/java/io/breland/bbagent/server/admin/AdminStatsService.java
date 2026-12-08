package io.breland.bbagent.server.admin;

import static io.breland.bbagent.server.StringSupport.firstNonBlank;
import static io.breland.bbagent.server.TimeSupport.offset;

import io.breland.bbagent.generated.model.AdminBucketModelStats;
import io.breland.bbagent.generated.model.AdminModelStats;
import io.breland.bbagent.generated.model.AdminSenderStats;
import io.breland.bbagent.generated.model.AdminStatsBucket;
import io.breland.bbagent.generated.model.AdminStatsPeriod;
import io.breland.bbagent.generated.model.AdminStatsPeriod.BucketSizeEnum;
import io.breland.bbagent.generated.model.AdminStatsResponse;
import io.breland.bbagent.generated.model.AdminToolAccountTypeStats;
import io.breland.bbagent.generated.model.AdminToolStats;
import io.breland.bbagent.server.agent.IncomingMessage;
import io.breland.bbagent.server.agent.canary.AgentCanaryService;
import io.breland.bbagent.server.agent.model_picker.ModelAccessService;
import io.breland.bbagent.server.analytics.UmamiAnalyticsService;
import io.breland.bbagent.server.metrics.AgentMessageMetric;
import io.breland.bbagent.server.metrics.AgentMetricsService;
import io.breland.bbagent.server.metrics.AgentMetricsStore;
import io.breland.bbagent.server.metrics.AgentToolMetric;
import io.breland.bbagent.server.metrics.AgentToolMetricEvent;
import io.breland.bbagent.server.metrics.MessageMetricTotals;
import io.breland.bbagent.server.metrics.OperationalMetricsService;
import io.breland.bbagent.server.metrics.ToolMetricTotals;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AdminStatsService implements AgentMetricsService {
  private static final String WORKFLOW_MODE = "CADENCE";
  private static final int TOP_SENDER_LIMIT = 10;
  private static final Duration MAX_HOURLY_PERIOD = Duration.ofDays(2);

  private final AgentMetricsStore metricsStore;
  private final ModelAccessService modelAccessService;
  private final @Nullable UmamiAnalyticsService umamiAnalyticsService;
  private final @Nullable OperationalMetricsService operationalMetricsService;
  private final @Nullable AgentCanaryService canaryService;

  @Transactional
  @Override
  public void recordAcceptedMessage(IncomingMessage message) {
    if (message == null || isCanaryAccount(message)) {
      return;
    }
    MetricContext context = metricContext(message);
    Instant now = Instant.now();
    AgentMessageMetric metric =
        new AgentMessageMetric(
            UUID.randomUUID().toString(),
            now,
            firstNonBlank(message.transportOrDefault(), "unknown"),
            StringUtils.trimToNull(message.messageGuid()),
            hashNullable(message.chatGuid()),
            context.userKeyHash(),
            context.modelKey(),
            context.modelLabel(),
            context.responsesModel(),
            context.premium(),
            WORKFLOW_MODE,
            now);
    metricsStore.saveMessageMetric(metric);
    if (operationalMetricsService != null) {
      operationalMetricsService.recordAcceptedMessage(
          firstNonBlank(message.metricTransport(), "unknown"),
          metric.modelKey(),
          metric.premium(),
          WORKFLOW_MODE);
    }
    recordAcceptedMessageAnalytics(metric, message.isGroup());
  }

  @Transactional
  @Override
  public void recordToolCall(AgentToolMetricEvent event) {
    if (event == null || event.message() == null) {
      return;
    }
    IncomingMessage message = event.message();
    if (isCanaryAccount(message)) {
      return;
    }
    MetricContext context = metricContext(message);
    Instant now = Instant.now();
    AgentToolMetric metric =
        new AgentToolMetric(
            UUID.randomUUID().toString(),
            now,
            firstNonBlank(message.transportOrDefault(), "unknown"),
            StringUtils.trimToNull(message.messageGuid()),
            hashNullable(message.chatGuid()),
            context.userKeyHash(),
            firstNonBlank(event.toolName(), "unknown"),
            firstNonBlank(event.toolCategory(), "other"),
            event.success(),
            StringUtils.trimToNull(event.failureType()),
            Math.max(0L, event.durationMillis()),
            context.modelKey(),
            context.modelLabel(),
            context.responsesModel(),
            context.premium(),
            WORKFLOW_MODE,
            now);
    metricsStore.saveToolMetric(metric);
    if (operationalMetricsService != null) {
      operationalMetricsService.recordAgentToolInvocation(
          firstNonBlank(message.metricTransport(), "unknown"),
          metric.toolName(),
          metric.toolCategory(),
          metric.success(),
          metric.failureType(),
          Duration.ofMillis(metric.durationMillis()));
    }
    recordToolCallAnalytics(metric);
  }

  @Transactional(readOnly = true)
  @Override
  public AdminStatsResponse getStatistics(Instant from, Instant to) {
    MessageMetricTotals totals = metricsStore.summarizeMessages(from, to);
    long messageCount = totals.messageCount();
    long activeUsers = totals.activeUsers();
    ToolMetricTotals toolTotals = metricsStore.summarizeTools(from, to);
    long toolCallCount = toolTotals.toolCallCount();
    BucketSizeEnum bucketSize =
        Duration.between(from, to).compareTo(MAX_HOURLY_PERIOD) <= 0
            ? BucketSizeEnum.HOUR
            : BucketSizeEnum.DAY;
    List<AgentMessageMetric> events = metricsStore.findMessageMetrics(from, to);

    return new AdminStatsResponse()
        .period(new AdminStatsPeriod().from(offset(from)).to(offset(to)).bucketSize(bucketSize))
        .totalMessages(messageCount)
        .activeUsers(activeUsers)
        .averageMessagesPerUser(ratio(messageCount, activeUsers))
        .totalToolCalls(toolCallCount)
        .successfulToolCalls(toolTotals.successfulToolCalls())
        .failedToolCalls(toolTotals.failedToolCalls())
        .toolSuccessRate(ratio(toolTotals.successfulToolCalls(), toolCallCount))
        .models(modelStats(from, to, messageCount))
        .senders(senderStats(events, messageCount))
        .timeline(bucketStats(from, to, bucketSize, events))
        .tools(toolStats(from, to, toolCallCount))
        .toolAccountTypes(toolAccountTypeStats(from, to, toolCallCount));
  }

  private void recordAcceptedMessageAnalytics(AgentMessageMetric metric, boolean group) {
    if (umamiAnalyticsService == null) return;
    Map<String, Object> data = new HashMap<>();
    data.put("transport", metric.transport());
    data.put("is_group", group);
    data.put("workflow_mode", metric.workflowMode());
    data.put("model_key", metric.modelKey());
    data.put("model_label", metric.modelLabel());
    data.put("responses_model", metric.responsesModel());
    data.put("is_premium", metric.premium());
    umamiAnalyticsService.track(
        "agent_message_accepted", "/server/agent/message", metric.userKeyHash(), data);
  }

  private void recordToolCallAnalytics(AgentToolMetric metric) {
    if (umamiAnalyticsService == null) return;
    Map<String, Object> data = new HashMap<>();
    data.put("transport", metric.transport());
    data.put("workflow_mode", metric.workflowMode());
    data.put("tool_name", metric.toolName());
    data.put("tool_category", metric.toolCategory());
    data.put("success", metric.success());
    data.put("failure_type", metric.failureType());
    data.put("duration_ms", metric.durationMillis());
    data.put("model_key", metric.modelKey());
    data.put("is_premium", metric.premium());
    umamiAnalyticsService.track(
        "agent_tool_call", "/server/agent/tool", metric.userKeyHash(), data);
  }

  private List<AdminModelStats> modelStats(Instant from, Instant to, long totalMessages) {
    return metricsStore.summarizeMessagesByModel(from, to).stream()
        .map(
            row ->
                new AdminModelStats()
                    .modelKey(firstNonBlank(row.modelKey(), "unknown"))
                    .modelLabel(firstNonBlank(row.modelLabel(), row.modelKey(), "Unknown"))
                    .responsesModel(firstNonBlank(row.responsesModel(), "unknown"))
                    .isPremium(row.premium())
                    .messageCount(row.messageCount())
                    .activeUsers(row.activeUsers())
                    .percentage(ratio(row.messageCount(), totalMessages)))
        .toList();
  }

  private static List<AdminBucketModelStats> modelCountStats(
      Map<BucketModelKey, Long> modelCounts) {
    return modelCounts.entrySet().stream()
        .sorted(Map.Entry.<BucketModelKey, Long>comparingByValue().reversed())
        .map(
            entry ->
                new AdminBucketModelStats()
                    .modelKey(entry.getKey().modelKey())
                    .modelLabel(entry.getKey().modelLabel())
                    .messageCount(entry.getValue()))
        .toList();
  }

  private List<AdminToolStats> toolStats(Instant from, Instant to, long totalToolCalls) {
    return metricsStore.summarizeToolsByTool(from, to).stream()
        .map(
            row ->
                new AdminToolStats()
                    .toolName(firstNonBlank(row.toolName(), "unknown"))
                    .toolCategory(firstNonBlank(row.toolCategory(), "other"))
                    .callCount(row.callCount())
                    .successfulCalls(row.successfulCalls())
                    .failedCalls(row.failedCalls())
                    .activeUsers(row.activeUsers())
                    .successRate(ratio(row.successfulCalls(), row.callCount()))
                    .averageDurationMs(row.averageDurationMs())
                    .lastUsedAt(offset(row.lastUsedAt()))
                    .percentage(ratio(row.callCount(), totalToolCalls)))
        .toList();
  }

  private List<AdminToolAccountTypeStats> toolAccountTypeStats(
      Instant from, Instant to, long totalToolCalls) {
    return metricsStore.summarizeToolsByAccountType(from, to).stream()
        .map(
            row ->
                new AdminToolAccountTypeStats()
                    .isPremium(row.premium())
                    .callCount(row.callCount())
                    .successfulCalls(row.successfulCalls())
                    .failedCalls(row.failedCalls())
                    .activeUsers(row.activeUsers())
                    .successRate(ratio(row.successfulCalls(), row.callCount()))
                    .percentage(ratio(row.callCount(), totalToolCalls)))
        .toList();
  }

  private List<AdminSenderStats> senderStats(List<AgentMessageMetric> events, long totalMessages) {
    Map<String, MutableSenderStats> senders = new HashMap<>();
    for (AgentMessageMetric event : events) {
      String accountKeyHash = firstNonBlank(event.userKeyHash(), "unknown");
      MutableSenderStats sender = senders.computeIfAbsent(accountKeyHash, MutableSenderStats::new);
      sender.record(event);
    }

    return senders.values().stream()
        .sorted(
            Comparator.comparingLong(MutableSenderStats::messageCount)
                .reversed()
                .thenComparing(MutableSenderStats::accountKeyHash))
        .limit(TOP_SENDER_LIMIT)
        .map(sender -> sender.toResponse(totalMessages))
        .toList();
  }

  private List<AdminStatsBucket> bucketStats(
      Instant from, Instant to, BucketSizeEnum bucketSize, List<AgentMessageMetric> events) {
    ChronoUnit unit = bucketSize == BucketSizeEnum.HOUR ? ChronoUnit.HOURS : ChronoUnit.DAYS;
    TreeMap<Instant, MutableBucket> buckets = new TreeMap<>();
    Instant cursor = from.truncatedTo(unit);
    while (cursor.isBefore(to)) {
      Instant end = cursor.plus(1, unit);
      buckets.put(cursor, new MutableBucket(cursor, end));
      cursor = end;
    }
    for (AgentMessageMetric event : events) {
      Instant start = event.occurredAt().truncatedTo(unit);
      MutableBucket bucket =
          buckets.computeIfAbsent(start, key -> new MutableBucket(key, key.plus(1, unit)));
      bucket.messageCount++;
      bucket.users.add(event.userKeyHash());
      BucketModelKey modelKey = new BucketModelKey(event.modelKey(), event.modelLabel());
      bucket.modelCounts.merge(modelKey, 1L, Long::sum);
    }
    return buckets.values().stream().map(MutableBucket::toResponse).toList();
  }

  private String hashNullable(String value) {
    String trimmed = StringUtils.trimToNull(value);
    return trimmed == null ? null : DigestUtils.sha256Hex(trimmed);
  }

  private static double ratio(long count, long total) {
    return total == 0 ? 0.0 : (double) count / total;
  }

  private MetricContext metricContext(IncomingMessage message) {
    var access = modelAccessService.resolve(message);
    String userKey =
        firstNonBlank(access.accountId(), message.sender(), message.chatGuid(), "unknown");
    return new MetricContext(
        DigestUtils.sha256Hex(userKey),
        firstNonBlank(access.currentModelKey(), "unknown"),
        firstNonBlank(access.currentModelLabel(), access.currentModelKey(), "Unknown"),
        firstNonBlank(access.responsesModel(), "unknown"),
        access.premium());
  }

  private boolean isCanaryAccount(IncomingMessage message) {
    if (canaryService == null) {
      return false;
    }
    try {
      return canaryService.isCanaryAccount(message);
    } catch (RuntimeException e) {
      return false;
    }
  }

  private record BucketModelKey(String modelKey, String modelLabel) {}

  private record MetricContext(
      String userKeyHash,
      String modelKey,
      String modelLabel,
      String responsesModel,
      boolean premium) {}

  private static class MutableSenderStats {
    private final String accountKeyHash;
    private long messageCount;
    private Instant lastSeenAt;
    private final Map<BucketModelKey, Long> modelCounts = new HashMap<>();

    private MutableSenderStats(String accountKeyHash) {
      this.accountKeyHash = accountKeyHash;
    }

    private String accountKeyHash() {
      return accountKeyHash;
    }

    private long messageCount() {
      return messageCount;
    }

    private void record(AgentMessageMetric event) {
      messageCount++;
      if (lastSeenAt == null || event.occurredAt().isAfter(lastSeenAt)) {
        lastSeenAt = event.occurredAt();
      }
      BucketModelKey modelKey = new BucketModelKey(event.modelKey(), event.modelLabel());
      modelCounts.merge(modelKey, 1L, Long::sum);
    }

    private AdminSenderStats toResponse(long totalMessages) {
      return new AdminSenderStats()
          .accountKeyHash(accountKeyHash)
          .accountBucket(AccountBuckets.fromHash(accountKeyHash))
          .messageCount(messageCount)
          .percentage(ratio(messageCount, totalMessages))
          .lastSeenAt(offset(lastSeenAt))
          .models(modelCountStats(modelCounts));
    }
  }

  private static class MutableBucket {
    private final Instant start;
    private final Instant end;
    private long messageCount;
    private final Set<String> users = new java.util.HashSet<>();
    private final Map<BucketModelKey, Long> modelCounts = new HashMap<>();

    private MutableBucket(Instant start, Instant end) {
      this.start = start;
      this.end = end;
    }

    private AdminStatsBucket toResponse() {
      return new AdminStatsBucket()
          .bucketStart(offset(start))
          .bucketEnd(offset(end))
          .messageCount(messageCount)
          .activeUsers((long) users.size())
          .models(modelCountStats(modelCounts));
    }
  }
}
