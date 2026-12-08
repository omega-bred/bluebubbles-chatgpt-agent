package io.breland.bbagent.server.agent.tools.bb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.breland.bbagent.server.agent.IncomingMessage;
import io.breland.bbagent.server.agent.tools.ToolContextFixture;
import io.breland.bbagent.server.agent.transport.bb.BBHttpClientWrapper;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class CurrentConversationInfoAgentToolTest {

  @Test
  void readsConversationInfoFromRawJsonWhenGroupIdIsNotUuid() throws Exception {
    ObjectMapper mapper = new ObjectMapper();
    var wrapper = mock(BBHttpClientWrapper.class);
    when(wrapper.getObjectMapper()).thenReturn(mapper);
    when(wrapper.getConversationInfoJson("any;+;chat193898160757775814"))
        .thenReturn(
            mapper.readTree(
                """
                {
                  "guid": "any;+;chat193898160757775814",
                  "displayName": "Wordling Wonders",
                  "chatIdentifier": "chat193898160757775814",
                  "groupId": "at_0_7E65761D-1B84-4FAF-BC17-7F485E7FDEC5",
                  "lastAddressedHandle": "+18035551212",
                  "participants": [
                    {"address": "+18035551212", "country": "US", "other": "ignored"}, {"address": "someone", "country": null}
                  ]
                }
                """));
    CurrentConversationInfoAgentTool toolProvider = new CurrentConversationInfoAgentTool(wrapper);
    String output =
        toolProvider
            .getTool()
            .handler()
            .apply(
                ToolContextFixture.with(incomingMessage("any;+;chat193898160757775814"))
                    .objectMapper(mapper)
                    .build(),
                mapper.createObjectNode());
    JsonNode result = mapper.readTree(output);

    assertEquals(
        mapper.readTree(
            """
        {"guid":"any;+;chat193898160757775814","display_name":"Wordling Wonders",
         "chat_identifier":"chat193898160757775814", "last_addressed_handle":"+18035551212",
         "participants":[{"handle":"+18035551212","country":"US"},{"handle":"someone"}]}
        """),
        result);
  }

  private static IncomingMessage incomingMessage(String chatGuid) {
    return new IncomingMessage(
        chatGuid,
        "message-guid",
        null,
        "what chat is this?",
        false,
        "iMessage",
        "+18035551212",
        true,
        Instant.now(),
        List.of(),
        false);
  }
}
