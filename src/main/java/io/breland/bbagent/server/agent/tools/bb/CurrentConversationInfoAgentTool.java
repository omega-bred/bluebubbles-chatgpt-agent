package io.breland.bbagent.server.agent.tools.bb;

import static io.breland.bbagent.server.agent.tools.JsonSchemaUtilities.jsonSchema;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.breland.bbagent.server.agent.IncomingMessage;
import io.breland.bbagent.server.agent.tools.AgentTool;
import io.breland.bbagent.server.agent.tools.ToolJson;
import io.breland.bbagent.server.agent.tools.ToolProvider;
import io.breland.bbagent.server.agent.transport.bb.BBHttpClientWrapper;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
public class CurrentConversationInfoAgentTool implements ToolProvider {
  public static final String TOOL_NAME = "current_conversation_info";
  private final BBHttpClientWrapper bbHttpClientWrapper;

  @Schema(description = "No-argument request for current conversation info.")
  public record CurrentConversationInfoRequest() {}

  public AgentTool getTool() {
    return new AgentTool(
        TOOL_NAME,
        "Fetch metadata about the current conversation (participants, display name, last message).",
        jsonSchema(CurrentConversationInfoRequest.class),
        false,
        (context, args) -> {
          String chatGuid = IncomingMessage.chatGuidOrNull(context.message());
          if (chatGuid == null) {
            return "no chat";
          }
          JsonNode response = bbHttpClientWrapper.getConversationInfoJson(chatGuid);
          if (response == null) {
            return "not found";
          }
          return ToolJson.stringify(
              bbHttpClientWrapper.getObjectMapper(),
              ConversationInfo.from(response),
              "failed to serialize conversation info");
        });
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  private record ConversationInfo(
      String guid,
      String displayName,
      String chatIdentifier,
      String lastAddressedHandle,
      List<Participant> participants) {
    static ConversationInfo from(JsonNode chat) {
      List<Participant> participants = new ArrayList<>();
      JsonNode nodes = chat.path("participants");
      if (nodes.isArray()) {
        for (var item : nodes) {
          participants.add(
              new Participant(
                  item.path("address").asText(null), item.path("country").asText(null)));
        }
      }
      return new ConversationInfo(
          chat.path("guid").asText(null),
          chat.path("displayName").asText(null),
          chat.path("chatIdentifier").asText(null),
          chat.path("lastAddressedHandle").asText(null),
          participants);
    }
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private record Participant(String handle, String country) {}
}
