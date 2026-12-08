package io.breland.bbagent.server.agent.tools.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.breland.bbagent.server.agent.IncomingMessage;
import io.breland.bbagent.server.agent.memory.ConversationMemoryModels.AuthorizedMemory;
import io.breland.bbagent.server.agent.memory.MemoryScopeResolver;
import io.breland.bbagent.server.agent.tools.AgentTool;
import io.breland.bbagent.server.agent.tools.ToolContext;
import io.breland.bbagent.server.agent.tools.ToolContextFixture;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class MemoryAgentToolTest {
  private final ObjectMapper mapper = new ObjectMapper();
  private final MemoryScopeResolver scope = mock(MemoryScopeResolver.class);
  private final IncomingMessage message =
      new IncomingMessage(
          "bluebubbles",
          "chat",
          "message",
          null,
          "tea",
          false,
          "iMessage",
          "alice",
          false,
          Instant.now(),
          List.of(),
          false);
  private final ToolContext context = ToolContextFixture.with(message).build();

  private final List<AgentTool> tools = new MemoryAgentTools(scope).getTools();

  private String call(String name, String args) throws Exception {
    var tool = tools.stream().filter(t -> t.name().equals(name)).findFirst().orElseThrow();
    return tool.handler().apply(context, mapper.readTree(args));
  }

  @Test
  void missingScopeRemainsUnavailableForAllMemoryTools() {
    var unavailable = new MemoryAgentTools(null).getTools();
    assertThat(unavailable)
        .extracting(AgentTool::name)
        .containsExactly("memory_save", "memory_get", "memory_update", "memory_delete");
    for (AgentTool tool : unavailable) {
      assertThat(tool.handler().apply(context, mapper.createObjectNode()))
          .as(tool.name())
          .isEqualTo("memory scope unavailable");
    }
  }

  @Test
  void saveQueuesSourceAndDoesNotClaimImmediateRetention() throws Exception {
    when(scope.primaryScope(context)).thenReturn(Optional.of("bank"));
    when(scope.save("bank", "Likes tea", message)).thenReturn("document");
    assertThat(call("memory_save", "{\"memory\":\" Likes tea \"}")).contains("queued", "document");
  }

  @Test
  void retrievalHasNoLegacyOrUnauthorizedFallback() throws Exception {
    when(scope.search(context, "tea")).thenReturn(List.of());
    assertThat(call("memory_get", "{}")).isEqualTo("not found");
    verify(scope).search(context, "tea");
    verifyNoMoreInteractions(scope);
  }

  @Test
  void returnsOnlyAvailableProvenanceAndReadOnlyStatus() throws Exception {
    when(scope.search(context, "tea"))
        .thenReturn(
            List.of(
                new AuthorizedMemory(
                    "artifact", "Meeting Saturday", "Planning", Instant.EPOCH, true, null),
                new AuthorizedMemory(null, "Likes tea", null, null, false, "document")));
    var result = mapper.readTree(call("memory_get", "{\"query\":\"tea\"}"));
    assertThat(result)
        .isEqualTo(
            mapper.readTree(
                """
        {"memories":[
          {"artifact_id":"artifact","memory":"Meeting Saturday","source_group":"Planning",
            "occurred_at":"1970-01-01T00:00:00Z","read_only":true},
          {"memory_id":"document","memory":"Likes tea","read_only":false}
        ]}
        """));
  }

  @Test
  void foreignAndCollectiveMemoryCannotBeMutated() throws Exception {
    when(scope.primaryScope(context)).thenReturn(Optional.of("bank"));
    String update = "{\"memory_id\":\"foreign\",\"memory\":\"new text\"}";
    String delete = "{\"memory_id\":\"foreign\"}";
    assertThat(call("memory_update", update)).contains("does not belong");
    assertThat(call("memory_delete", delete)).contains("does not belong");
    when(scope.isReadOnlyMemory("foreign")).thenReturn(true);
    assertThat(call("memory_update", update)).contains("read-only");
    assertThat(call("memory_delete", delete)).contains("read-only");
    verify(scope, never()).delete(anyString(), anyString());
    verify(scope, never()).update(anyString(), anyString(), anyString());
  }

  @Test
  void updatesAndDeletesOnlyTheSelectedDocumentInItsCurrentBank() throws Exception {
    when(scope.primaryScope(context)).thenReturn(Optional.of("bank"));
    when(scope.ownsMemory("bank", "doc")).thenReturn(true);
    when(scope.update("bank", "doc", "new text")).thenReturn(true);
    when(scope.delete("bank", "doc")).thenReturn(true);
    assertThat(call("memory_update", "{\"memory_id\":\"doc\"}")).isEqualTo("missing memory");
    assertThat(call("memory_update", "{\"memory_id\":\"doc\",\"memory\":\" new text \"}"))
        .startsWith("update queued");
    assertThat(call("memory_delete", "{\"memory_id\":\"doc\"}")).contains("deletion queued");
    verify(scope).delete("bank", "doc");
  }
}
