package io.breland.bbagent.server.agent.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.openai.client.OpenAIClient;
import com.openai.models.responses.ResponseFunctionToolCall;
import com.openai.models.responses.ResponseInputItem;
import io.breland.bbagent.server.agent.IncomingMessage;
import io.breland.bbagent.server.agent.cadence.CadenceWorkflowLauncher;
import io.breland.bbagent.server.agent.memory.MemoryScopeResolver;
import io.breland.bbagent.server.agent.profile.AgentProfileService;
import io.breland.bbagent.server.agent.tools.gcal.GcalClient;
import io.breland.bbagent.server.agent.tools.giphy.GiphyClient;
import io.breland.bbagent.server.agent.tools.kubernetes.KubernetesPodLogsAgentTool;
import io.breland.bbagent.server.agent.tools.kubernetes.KubernetesReadOnlyAgentTool;
import io.breland.bbagent.server.agent.tools.memory.ConfigureGroupCatchupAgentTool;
import io.breland.bbagent.server.agent.tools.memory.GetGroupCatchupAgentTool;
import io.breland.bbagent.server.agent.tools.memory.HindsightClient;
import io.breland.bbagent.server.agent.tools.search.ToolSearchAgentTool;
import io.breland.bbagent.server.agent.tools.wallart.WallartConversationAccess;
import io.breland.bbagent.server.agent.tools.wallart.WallartMcpAgentTool;
import io.breland.bbagent.server.agent.tools.wallart.WallartMcpClient;
import io.breland.bbagent.server.agent.transport.MessageTransportRegistry;
import io.breland.bbagent.server.agent.transport.bb.BBHttpClientWrapper;
import io.breland.bbagent.server.agent.transport.bb.BlueBubblesMessageTransport;
import io.breland.bbagent.server.agent.transport.lxmf.LxmfBridgeClient;
import io.breland.bbagent.server.agent.transport.lxmf.LxmfMessageTransport;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AgentToolRegistryTest {
  private static final String KUBERNETES_TOOL_ALLOWED_ACCOUNT_ID =
      "9f80c2a0-de6f-4c56-8027-29b1673bb0d5";
  private static final String LEGACY_ALLOWED_SENDER = "+18033861737";

  @ParameterizedTest
  @ValueSource(
      strings = {
        """
        ["send_text", "send_reaction", "send_text", null, false, 17, "", "  ", "send_reaction"]
        """,
        """
        {"tool_references": ["send_reaction", "send_text"], "tool_name": "send_reaction",
         "toolName": "send_text", "toolNames": ["send_text", null], "tool_names": ["send_reaction"],
         "toolReferences": [{"toolName": "send_text", "tool_name": "send_reaction"}]}
        """,
        """
        ["send_text", {"toolReferences": ["send_reaction", ["send_text", "send_reaction"],
         {"tool_name": null}]}]
        """
      })
  void searchedToolsPreserveOrderAndResolveTheAccountOnce(String output) {
    AgentProfileService profile = mock(AgentProfileService.class);
    AgentToolRegistry registry = registryForProfile(profile, null, null, true);
    IncomingMessage message = groupMessage();

    assertEquals(
        List.of(ToolSearchAgentTool.TOOL_NAME, "send_text", "send_reaction"),
        toolsForSearchOutput(registry, message, output).stream().map(AgentTool::name).toList());
    verify(profile).resolveOrCreateAccountId(message);
  }

  @Test
  void preloadsComeFirstAndShareAccessChecksWithSearchResults() {
    AgentProfileService profile = mock(AgentProfileService.class);
    var registry = registryForProfile(profile, null, null, true);
    var message = directMessage("alice");
    var selected =
        toolsForSearchOutput(
            registry,
            message,
            "[\"send_text\", \"send_reaction\", \"get_group_icon\", \"missing\"]",
            "send_reaction",
            "send_reaction",
            ToolSearchAgentTool.TOOL_NAME,
            "get_group_icon");
    assertEquals(
        List.of(ToolSearchAgentTool.TOOL_NAME, "send_reaction", "send_text"),
        selected.stream().map(AgentTool::name).toList());
    verify(profile).resolveOrCreateAccountId(message);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "  ",
        "null",
        "false",
        "12",
        "[null, {}, \"\", \"  \", false, 17]",
        "{\"name\": \"send_text\"}",
        "not json"
      })
  void emptyOrUnsupportedSearchOutputsDoNotResolveAnyTools(String output) {
    AgentProfileService profile = mock(AgentProfileService.class);
    AgentToolRegistry registry = registryForProfile(profile, null, null, true);

    assertEquals(
        List.of(ToolSearchAgentTool.TOOL_NAME),
        toolsForSearchOutput(registry, groupMessage(), output).stream()
            .map(AgentTool::name)
            .toList());
    verify(profile, never()).resolveOrCreateAccountId(any());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "load_conversation_images",
        "get_contact_photo",
        "send_text",
        "send_reaction",
        "search_convo_history",
        "current_conversation_info",
        "rename_conversation",
        "set_group_icon",
        "get_group_icon",
        "configure_group_memory",
        "send_giphy",
        "get_thread_context",
        "send_poll",
        "read_poll"
      })
  void blueChatToolCategoriesDoNotMakeToolsAvailableOnLxmf(String toolName) {
    var registry = registryForAccount("account-1");
    var lxmf =
        new IncomingMessage(
            "lxmf",
            "lxmf:sender",
            "incoming",
            null,
            "hello",
            false,
            "LXMF",
            "sender",
            false,
            Instant.EPOCH,
            List.of(),
            false);

    assertEquals("bluebubbles", registry.toolCategory(toolName));
    if ("send_text".equals(toolName)) {
      assertNotNull(registry.resolveTool(toolName, lxmf));
    } else {
      assertNull(registry.resolveTool(toolName, lxmf));
    }
  }

  @Test
  void groupIconIsDiscoverableOnlyInBlueChatGroups() throws Exception {
    var registry = registryForAccount("account-1");
    var mapper = new ObjectMapper();
    var group = groupMessage();
    assertNotNull(registry.resolveTool("get_group_icon", group));
    assertEquals("bluebubbles", registry.toolCategory("get_group_icon"));
    assertNull(registry.resolveTool("get_group_icon", directMessage("alice")));
    var lxmf =
        new IncomingMessage(
            "lxmf",
            "group",
            "incoming",
            null,
            "show group photo",
            false,
            "lxmf",
            "sender",
            true,
            Instant.EPOCH,
            List.of(),
            false);
    assertNull(registry.resolveTool("get_group_icon", lxmf));
    assertNull(registry.resolveTool("load_conversation_images", lxmf));
    assertNull(registry.resolveTool("get_contact_photo", lxmf));
    assertNotNull(registry.resolveTool("load_conversation_images", group));
    assertNotNull(registry.resolveTool("load_conversation_images", directMessage("alice")));
    var args =
        mapper
            .createObjectNode()
            .put("query", "retrieve current group icon photo")
            .put("categoryFilter", "bluebubbles")
            .put("maxResults", 5);
    assertTrue(
        toolSearch(registry, mapper, ToolContextFixture.with(group).build(), args)
            .contains("get_group_icon"));
    assertFalse(
        toolSearch(registry, mapper, ToolContextFixture.with(directMessage("alice")).build(), args)
            .contains("get_group_icon"));
  }

  @Test
  void contactPhotoIsDiscoverableForDirectAndGroupBlueChat() throws Exception {
    var registry = registryForAccount("account-1");
    var mapper = new ObjectMapper();
    assertNotNull(registry.resolveTool("get_contact_photo", groupMessage()));
    assertNotNull(registry.resolveTool("get_contact_photo", directMessage("alice")));
    assertEquals("bluebubbles", registry.toolCategory("get_contact_photo"));
    var args =
        mapper
            .createObjectNode()
            .put("query", "view send my contact profile photo")
            .put("categoryFilter", "bluebubbles")
            .put("maxResults", 5);
    assertTrue(
        toolSearch(registry, mapper, ToolContextFixture.with(directMessage("alice")).build(), args)
            .contains("get_contact_photo"));
  }

  @Test
  void includesKubernetesToolsForAllowedAccountId() {
    AgentToolRegistry registry = registryForAccount(KUBERNETES_TOOL_ALLOWED_ACCOUNT_ID);

    Set<String> tools = toolNames(registry.availableTools(directMessage("someone-else")));

    assertTrue(tools.contains(KubernetesReadOnlyAgentTool.TOOL_NAME));
    assertTrue(tools.contains(KubernetesPodLogsAgentTool.TOOL_NAME));
    assertNotNull(
        registry.resolveTool(KubernetesPodLogsAgentTool.TOOL_NAME, directMessage("someone-else")));
  }

  @Test
  void legacyAllowedSenderDoesNotExposeKubernetesToolsForDifferentAccount() {
    AgentToolRegistry registry = registryForAccount("different-account");

    Set<String> tools = toolNames(registry.availableTools(directMessage(LEGACY_ALLOWED_SENDER)));

    assertFalse(tools.contains(KubernetesReadOnlyAgentTool.TOOL_NAME));
    assertFalse(tools.contains(KubernetesPodLogsAgentTool.TOOL_NAME));
    assertNull(
        registry.resolveTool(
            KubernetesPodLogsAgentTool.TOOL_NAME, directMessage(LEGACY_ALLOWED_SENDER)));
  }

  @Test
  void groupMessagesDoNotExposeKubernetesToolsEvenForAllowedAccount() {
    AgentToolRegistry registry = registryForAccount(KUBERNETES_TOOL_ALLOWED_ACCOUNT_ID);

    Set<String> tools = toolNames(registry.availableTools(groupMessage()));

    assertFalse(tools.contains(KubernetesReadOnlyAgentTool.TOOL_NAME));
    assertFalse(tools.contains(KubernetesPodLogsAgentTool.TOOL_NAME));
  }

  @Test
  void exposesWallartToolOnlyWhenConversationAccessAllowsIt() {
    WallartConversationAccess access = mock(WallartConversationAccess.class);
    IncomingMessage allowedDirect = directMessage(LEGACY_ALLOWED_SENDER);
    IncomingMessage allowedGroup = groupMessage();
    IncomingMessage deniedDirect = directMessage("someone-else");
    when(access.isAllowed(allowedDirect)).thenReturn(true);
    when(access.isAllowed(allowedGroup)).thenReturn(true);
    when(access.isAllowed(deniedDirect)).thenReturn(false);
    WallartMcpAgentTool wallartTool =
        new WallartMcpAgentTool(
            mock(WallartMcpClient.class),
            access,
            mock(io.breland.bbagent.server.agent.tools.wallart.WallartImageInputs.class),
            mock(BBHttpClientWrapper.class));
    AgentToolRegistry registry = registryForAccount("account-1", null, wallartTool);

    for (String name : WallartMcpAgentTool.TOOL_NAMES) {
      assertTrue(toolNames(registry.availableTools(allowedDirect)).contains(name));
      assertTrue(toolNames(registry.availableTools(allowedGroup)).contains(name));
      assertFalse(toolNames(registry.availableTools(deniedDirect)).contains(name));
      assertNotNull(registry.resolveTool(name, allowedGroup));
      assertNull(registry.resolveTool(name, deniedDirect));
      assertEquals("wallart", registry.toolCategory(name));
    }
  }

  @Test
  void discoversWallartImageToolsThroughNaturalLanguageSearch() throws Exception {
    var mapper = new ObjectMapper();
    var access = mock(WallartConversationAccess.class);
    var allowed = directMessage(LEGACY_ALLOWED_SENDER);
    var denied = directMessage("someone-else");
    when(access.isAllowed(allowed)).thenReturn(true);
    var wallart =
        new WallartMcpAgentTool(
            mock(WallartMcpClient.class),
            access,
            mock(io.breland.bbagent.server.agent.tools.wallart.WallartImageInputs.class),
            mock(BBHttpClientWrapper.class));
    var registry = registryForAccount("account-1", null, wallart);
    for (var entry :
        Map.of(
                "send current wall art photo",
                "getCurrentArt",
                "display an uploaded photo without AI generation",
                "showImage",
                "combine reference images with a prompt",
                "composeArt",
                "check art workflow status",
                "getArtStatus")
            .entrySet()) {
      var args =
          mapper
              .createObjectNode()
              .put("query", entry.getKey())
              .put("categoryFilter", "wallart")
              .put("maxResults", 5);
      assertTrue(
          toolSearch(registry, mapper, ToolContextFixture.with(allowed).build(), args)
              .contains(entry.getValue()));
      assertTrue(
          toolSearch(registry, mapper, ToolContextFixture.with(denied).build(), args).isEmpty());
    }
  }

  @Test
  void toolSearchOnlyReturnsToolsAllowedForCurrentMessage() throws Exception {
    ObjectMapper mapper = new ObjectMapper();
    AgentToolRegistry allowedRegistry = registryForAccount(KUBERNETES_TOOL_ALLOWED_ACCOUNT_ID);
    AgentToolRegistry deniedRegistry = registryForAccount("different-account");
    ObjectNode args = mapper.createObjectNode();
    args.put("query", KubernetesPodLogsAgentTool.TOOL_NAME);
    args.put("maxResults", 10);

    List<String> allowedNames =
        toolSearch(
            allowedRegistry,
            mapper,
            ToolContextFixture.with(directMessage("someone-else")).objectMapper(mapper).build(),
            args);
    List<String> deniedNames =
        toolSearch(
            deniedRegistry,
            mapper,
            ToolContextFixture.with(directMessage("someone-else")).objectMapper(mapper).build(),
            args);

    assertTrue(allowedNames.contains(KubernetesPodLogsAgentTool.TOOL_NAME));
    assertFalse(deniedNames.contains(KubernetesPodLogsAgentTool.TOOL_NAME));
  }

  @Test
  void toolSearchFindsRepresentativeToolsFromNaturalLanguageQueries() throws Exception {
    ObjectMapper mapper = new ObjectMapper();
    AgentToolRegistry registry = registryForAccount("different-account");
    ToolContext context =
        ToolContextFixture.with(directMessage("someone-else")).objectMapper(mapper).build();
    Map<String, String> expectedToolByQuery =
        Map.of(
            "send a plain text message", "send_text",
            "create an event in google calendar", "create_event",
            "remember a user preference", "memory_save",
            "schedule a reminder for later", "schedule_event",
            "change the assistant name", "assistant_name_tool");

    for (Map.Entry<String, String> entry : expectedToolByQuery.entrySet()) {
      ObjectNode args = mapper.createObjectNode();
      args.put("query", entry.getKey());
      args.put("maxResults", 5);

      List<String> matches = toolSearch(registry, mapper, context, args);

      assertTrue(
          matches.contains(entry.getValue()),
          () -> entry.getKey() + " should find " + entry.getValue() + " but got " + matches);
    }
  }

  @Test
  void groupCatchupIsAvailableInDirectAndGroupChatsWhileConfigurationRemainsDirectOnly() {
    AgentToolRegistry registry = registryForAccount("account-1", mock(MemoryScopeResolver.class));

    assertTrue(
        toolNames(registry.availableTools(directMessage("person")))
            .contains(GetGroupCatchupAgentTool.TOOL_NAME));
    assertTrue(
        toolNames(registry.availableTools(groupMessage()))
            .contains(GetGroupCatchupAgentTool.TOOL_NAME));
    assertNotNull(registry.resolveTool(GetGroupCatchupAgentTool.TOOL_NAME, groupMessage()));
    assertTrue(
        toolNames(registry.availableTools(directMessage("person")))
            .contains(ConfigureGroupCatchupAgentTool.TOOL_NAME));
    assertFalse(
        toolNames(registry.availableTools(groupMessage()))
            .contains(ConfigureGroupCatchupAgentTool.TOOL_NAME));
    assertNull(registry.resolveTool(ConfigureGroupCatchupAgentTool.TOOL_NAME, groupMessage()));
  }

  private static AgentToolRegistry registryForAccount(String accountId) {
    return registryForAccount(accountId, null);
  }

  private static AgentToolRegistry registryForAccount(
      String accountId, MemoryScopeResolver memoryScopeResolver) {
    return registryForAccount(accountId, memoryScopeResolver, null);
  }

  private static AgentToolRegistry registryForAccount(
      String accountId,
      MemoryScopeResolver memoryScopeResolver,
      WallartMcpAgentTool wallartMcpAgentTool) {
    AgentProfileService profile = mock(AgentProfileService.class);
    when(profile.resolveOrCreateAccountId(any())).thenReturn(Optional.ofNullable(accountId));
    return registryForProfile(profile, memoryScopeResolver, wallartMcpAgentTool, true);
  }

  @Test
  void disabledHindsightHasNoMemoryTools() {
    var registry = registryForProfile(mock(AgentProfileService.class), null, null, false);
    for (String tool : List.of("memory_save", "memory_get", "memory_update", "memory_delete")) {
      assertNull(registry.resolveTool(tool, directMessage("alice")));
    }
  }

  private static AgentToolRegistry registryForProfile(
      AgentProfileService profileService,
      MemoryScopeResolver memoryScopeResolver,
      WallartMcpAgentTool wallartMcpAgentTool,
      boolean memoryEnabled) {
    BBHttpClientWrapper bbHttpClientWrapper = mock(BBHttpClientWrapper.class);
    HindsightClient memory = mock(HindsightClient.class);
    when(memory.isConfigured()).thenReturn(memoryEnabled);
    return new AgentToolRegistry(
        bbHttpClientWrapper,
        memory,
        mock(GcalClient.class),
        null,
        mock(GiphyClient.class),
        new MessageTransportRegistry(
            List.of(
                new BlueBubblesMessageTransport(bbHttpClientWrapper),
                new LxmfMessageTransport(mock(LxmfBridgeClient.class)))),
        new ObjectMapper(),
        () -> mock(OpenAIClient.class),
        null,
        null,
        mock(CadenceWorkflowLauncher.class),
        profileService,
        null,
        null,
        null,
        memoryScopeResolver,
        wallartMcpAgentTool,
        null);
  }

  private static Set<String> toolNames(List<AgentTool> tools) {
    return tools.stream().map(AgentTool::name).collect(Collectors.toSet());
  }

  private static List<AgentTool> toolsForSearchOutput(
      AgentToolRegistry registry, IncomingMessage message, String output, String... preloaded) {
    return registry.toolsForModel(
        message,
        List.of(
            ResponseInputItem.ofFunctionCall(
                ResponseFunctionToolCall.builder()
                    .name(ToolSearchAgentTool.TOOL_NAME)
                    .arguments("{}")
                    .callId("search-1")
                    .build()),
            ResponseInputItem.ofFunctionCallOutput(
                ResponseInputItem.FunctionCallOutput.builder()
                    .callId("search-1")
                    .output(output)
                    .build())),
        List.of(preloaded));
  }

  private static List<String> toolSearch(
      AgentToolRegistry registry, ObjectMapper mapper, ToolContext context, ObjectNode args)
      throws Exception {
    AgentTool tool = registry.resolveTool(ToolSearchAgentTool.TOOL_NAME, context.message());
    assertNotNull(tool);
    String output = tool.handler().apply(context, args);
    return mapper.readValue(output, new TypeReference<List<String>>() {});
  }

  private static IncomingMessage directMessage(String sender) {
    return message(sender, false);
  }

  private static IncomingMessage groupMessage() {
    return message("group-member", true);
  }

  private static IncomingMessage message(String sender, boolean isGroup) {
    return new IncomingMessage(
        "iMessage;+;chat",
        "msg-1",
        null,
        "hello",
        false,
        "iMessage",
        sender,
        isGroup,
        Instant.EPOCH,
        List.of(),
        false);
  }
}
