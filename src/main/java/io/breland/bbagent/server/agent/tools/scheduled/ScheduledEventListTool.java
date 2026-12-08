package io.breland.bbagent.server.agent.tools.scheduled;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.breland.bbagent.server.agent.IncomingMessage;
import io.breland.bbagent.server.agent.cadence.CadenceWorkflowLauncher;
import io.breland.bbagent.server.agent.cadence.CadenceWorkflowLauncher.ScheduledWorkflowSummary;
import io.breland.bbagent.server.agent.tools.AgentTool;
import io.breland.bbagent.server.agent.tools.JsonSchemaUtilities;
import io.breland.bbagent.server.agent.tools.ToolJson;
import io.breland.bbagent.server.agent.tools.ToolProvider;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public class ScheduledEventListTool implements ToolProvider {
  public static final String TOOL_NAME = "scheduled_event_list";
  private final CadenceWorkflowLauncher cadenceWorkflowLauncher;

  public ScheduledEventListTool(CadenceWorkflowLauncher cadenceWorkflowLauncher) {
    this.cadenceWorkflowLauncher =
        Objects.requireNonNull(cadenceWorkflowLauncher, "cadenceWorkflowLauncher");
  }

  public AgentTool getTool() {
    return new AgentTool(
        TOOL_NAME,
        "List scheduled events for the current conversation.",
        JsonSchemaUtilities.NO_ARGUMENTS,
        false,
        (context, args) -> {
          String chatGuid = IncomingMessage.chatGuidOrNull(context.message());
          if (chatGuid == null) {
            return "missing chat";
          }
          String prefix = ScheduledEventTool.buildWorkflowIdPrefix(chatGuid);
          List<ScheduledWorkflowSummary> summaries =
              cadenceWorkflowLauncher.listScheduledWorkflows(prefix);
          return ToolJson.stringify(
              context.getMapper(),
              sanitizeSummaries(chatGuid, summaries),
              "failed to serialize scheduled events");
        });
  }

  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  private record ScheduledEvent(
      String scheduledEventId,
      String runId,
      String workflowType,
      String status,
      Long startTimeMillis,
      Long executionTimeMillis,
      Map<String, Object> memo) {}

  private static List<ScheduledEvent> sanitizeSummaries(
      String chatGuid, List<ScheduledWorkflowSummary> summaries) {
    if (summaries == null) return List.of();
    var events = new ArrayList<ScheduledEvent>();
    for (var summary : summaries) {
      if (summary == null) continue;
      String id = ScheduledEventTool.scheduledEventId(chatGuid, summary.workflowId());
      if (id != null) {
        events.add(
            new ScheduledEvent(
                id,
                summary.runId(),
                summary.workflowType(),
                summary.status(),
                summary.startTimeMillis(),
                summary.executionTimeMillis(),
                sanitizeMemo(summary.memo())));
      }
    }
    return events;
  }

  private static Map<String, Object> sanitizeMemo(Map<String, Object> memo) {
    if (memo == null || memo.isEmpty()) {
      return Map.of();
    }
    Map<String, Object> sanitized = new LinkedHashMap<>(memo);
    sanitized.remove("chatGuid");
    return sanitized;
  }
}
