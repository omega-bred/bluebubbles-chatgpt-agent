package io.breland.bbagent.server.agent.tools;

import io.breland.bbagent.server.agent.tools.bb.RenameConversationAgentTool;
import io.breland.bbagent.server.agent.tools.bb.SendReactionAgentTool;
import io.breland.bbagent.server.agent.tools.bb.SendTextAgentTool;
import io.breland.bbagent.server.agent.tools.bb.SetGroupIconAgentTool;
import io.breland.bbagent.server.agent.tools.giphy.SendGiphyAgentTool;
import java.util.HashMap;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

@Slf4j
public final class AgentToolLoopGuard {

  private static final int MAX_IDENTICAL_CALLS = 2;

  private static final Map<String, Integer> MAX_CALLS_BY_TOOL =
      Map.of(
          SendGiphyAgentTool.TOOL_NAME, 1,
          SendTextAgentTool.TOOL_NAME, 2,
          SendReactionAgentTool.TOOL_NAME, 2,
          RenameConversationAgentTool.TOOL_NAME, 1,
          SetGroupIconAgentTool.TOOL_NAME, 1);

  private final Map<String, Integer> callsByTool = new HashMap<>();
  private final Map<CallSignature, Integer> callsBySignature = new HashMap<>();

  private record CallSignature(String toolName, String arguments) {}

  public boolean shouldBlock(String toolName, String arguments) {
    if (StringUtils.isBlank(toolName)) {
      return false;
    }
    int toolCalls = callsByTool.merge(toolName, 1, Integer::sum);
    if (toolCalls > MAX_CALLS_BY_TOOL.getOrDefault(toolName, Integer.MAX_VALUE)) {
      log.warn(
          "Blocking repeated tool call for {} after {} calls in one turn", toolName, toolCalls);
      return true;
    }
    var signature = new CallSignature(toolName, StringUtils.trimToEmpty(arguments));
    if (callsBySignature.merge(signature, 1, Integer::sum) > MAX_IDENTICAL_CALLS) {
      log.warn("Blocking repeated identical calls to {}", toolName);
      return true;
    }
    return false;
  }
}
