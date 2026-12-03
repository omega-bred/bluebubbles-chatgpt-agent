package io.breland.bbagent.server.agent.tools.bb;

import static io.breland.bbagent.server.agent.tools.JsonSchemaUtilities.jsonSchema;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import io.breland.bbagent.generated.bluebubblesclient.model.Message;
import io.breland.bbagent.server.agent.IncomingMessage;
import io.breland.bbagent.server.agent.cadence.models.IncomingAttachment;
import io.breland.bbagent.server.agent.tools.AgentTool;
import io.breland.bbagent.server.agent.tools.ToolJson;
import io.breland.bbagent.server.agent.tools.ToolProvider;
import io.breland.bbagent.server.agent.transport.bb.BBHttpClientWrapper;
import io.breland.bbagent.server.agent.transport.bb.BlueBubblesHandleAddress;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;
import org.springframework.lang.Nullable;

public class SearchConvoHistoryAgentTool implements ToolProvider {
  public static final String TOOL_NAME = "search_convo_history";
  private final BBHttpClientWrapper bbHttpClientWrapper;

  @Schema(description = "Search recent message history for the current conversation.")
  public record SearchConversationHistoryRequest(
      @Schema(
              description =
                  "Optional substring query for message text. Omit to include photo-only messages; image contents are not text-searchable.")
          String query,
      @Schema(description = "Maximum number of messages to return.") Integer limit,
      @Schema(description = "Offset for pagination.") Integer offset) {}

  private record SearchConversationHistoryResponse(List<HistoryMessage> messages) {}

  @JsonPropertyOrder({"guid", "text", "dateCreated", "sender", "isFromMe", "attachments"})
  private record HistoryMessage(
      @Nullable UUID guid,
      @Nullable String text,
      @Nullable Long dateCreated,
      @Nullable String sender,
      @Nullable Boolean isFromMe,
      List<IncomingAttachment> attachments) {}

  public SearchConvoHistoryAgentTool(BBHttpClientWrapper bbHttpClientWrapper) {
    this.bbHttpClientWrapper = bbHttpClientWrapper;
  }

  public AgentTool getTool() {
    return new AgentTool(
        TOOL_NAME,
        "Search recent message history for the current conversation. The tool only supports case"
            + " insensitive substring searches when searching for text - so you may need to use it"
            + " multiple times with variations of the target text. It is limited to 1 month of"
            + " history. Returns attachment metadata and message GUIDs. Omit query to find photos"
            + " without captions, paginate with offset, then use load_conversation_images to inspect"
            + " or reuse selected photos as actual model image inputs.",
        jsonSchema(SearchConversationHistoryRequest.class),
        false,
        (context, args) -> {
          String chatGuid = IncomingMessage.chatGuidOrNull(context.message());
          if (chatGuid == null) {
            return "no chat";
          }
          SearchConversationHistoryRequest request =
              context.getMapper().convertValue(args, SearchConversationHistoryRequest.class);
          String query = request.query();
          Integer limit = request.limit();
          Integer offset = request.offset();
          List<Message> bbMessages =
              bbHttpClientWrapper.searchConversationHistory(chatGuid, query, limit, offset);
          if (bbMessages == null) {
            return "not found";
          }
          List<HistoryMessage> messages =
              bbMessages.stream()
                  .map(
                      msg ->
                          new HistoryMessage(
                              msg.getGuid(),
                              msg.getText(),
                              msg.getDateCreated(),
                              BlueBubblesHandleAddress.from(msg.getHandle()),
                              msg.getIsFromMe(),
                              IncomingAttachment.fromHistory(
                                  msg.getAttachments(), context.getMapper())))
                  .toList();
          return ToolJson.stringify(
              bbHttpClientWrapper.getObjectMapper(),
              new SearchConversationHistoryResponse(messages),
              "failed to serialize messages");
        });
  }
}
