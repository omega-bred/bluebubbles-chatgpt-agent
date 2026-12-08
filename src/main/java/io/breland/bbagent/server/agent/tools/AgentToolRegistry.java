package io.breland.bbagent.server.agent.tools;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openai.client.OpenAIClient;
import com.openai.models.responses.ResponseInputItem;
import io.breland.bbagent.server.agent.IncomingMessage;
import io.breland.bbagent.server.agent.cadence.CadenceWorkflowLauncher;
import io.breland.bbagent.server.agent.memory.ConversationMemorySettingsService;
import io.breland.bbagent.server.agent.memory.MemoryScopeResolver;
import io.breland.bbagent.server.agent.model_picker.ModelAccessService;
import io.breland.bbagent.server.agent.profile.AgentProfileService;
import io.breland.bbagent.server.agent.tools.assistant.AssistantNameAgentTool;
import io.breland.bbagent.server.agent.tools.assistant.AssistantResponsivenessAgentTool;
import io.breland.bbagent.server.agent.tools.bb.CurrentConversationInfoAgentTool;
import io.breland.bbagent.server.agent.tools.bb.GetContactPhotoAgentTool;
import io.breland.bbagent.server.agent.tools.bb.GetGroupIconAgentTool;
import io.breland.bbagent.server.agent.tools.bb.GetThreadContextAgentTool;
import io.breland.bbagent.server.agent.tools.bb.LoadConversationImagesAgentTool;
import io.breland.bbagent.server.agent.tools.bb.ReadPollAgentTool;
import io.breland.bbagent.server.agent.tools.bb.RenameConversationAgentTool;
import io.breland.bbagent.server.agent.tools.bb.SearchConvoHistoryAgentTool;
import io.breland.bbagent.server.agent.tools.bb.SendPollAgentTool;
import io.breland.bbagent.server.agent.tools.bb.SendReactionAgentTool;
import io.breland.bbagent.server.agent.tools.bb.SendTextAgentTool;
import io.breland.bbagent.server.agent.tools.bb.SetGroupIconAgentTool;
import io.breland.bbagent.server.agent.tools.feedback.FeedbackAgentTool;
import io.breland.bbagent.server.agent.tools.gayodex.GayodexAgentTools;
import io.breland.bbagent.server.agent.tools.gcal.CreateEventAgentTool;
import io.breland.bbagent.server.agent.tools.gcal.DeleteEventAgentTool;
import io.breland.bbagent.server.agent.tools.gcal.GcalClient;
import io.breland.bbagent.server.agent.tools.gcal.GetCurrentTimeAgentTool;
import io.breland.bbagent.server.agent.tools.gcal.GetEventAgentTool;
import io.breland.bbagent.server.agent.tools.gcal.GetFreebusyAgentTool;
import io.breland.bbagent.server.agent.tools.gcal.ListCalendarsAgentTool;
import io.breland.bbagent.server.agent.tools.gcal.ListColorsAgentTool;
import io.breland.bbagent.server.agent.tools.gcal.ListEventsAgentTool;
import io.breland.bbagent.server.agent.tools.gcal.ManageAccountsAgentTool;
import io.breland.bbagent.server.agent.tools.gcal.RespondToEventAgentTool;
import io.breland.bbagent.server.agent.tools.gcal.SearchEventsAgentTool;
import io.breland.bbagent.server.agent.tools.gcal.UpdateEventAgentTool;
import io.breland.bbagent.server.agent.tools.giphy.GiphyClient;
import io.breland.bbagent.server.agent.tools.giphy.SendGiphyAgentTool;
import io.breland.bbagent.server.agent.tools.kubernetes.KubernetesPodLogsAgentTool;
import io.breland.bbagent.server.agent.tools.kubernetes.KubernetesReadOnlyAgentTool;
import io.breland.bbagent.server.agent.tools.limits.GetUsageLimitsAgentTool;
import io.breland.bbagent.server.agent.tools.memory.ConfigureGroupCatchupAgentTool;
import io.breland.bbagent.server.agent.tools.memory.ConfigureGroupMemoryAgentTool;
import io.breland.bbagent.server.agent.tools.memory.GetGroupCatchupAgentTool;
import io.breland.bbagent.server.agent.tools.memory.HindsightClient;
import io.breland.bbagent.server.agent.tools.memory.MemoryAgentTools;
import io.breland.bbagent.server.agent.tools.model.SetPreferredModelAgentTool;
import io.breland.bbagent.server.agent.tools.scheduled.ScheduledEventDeleteTool;
import io.breland.bbagent.server.agent.tools.scheduled.ScheduledEventListTool;
import io.breland.bbagent.server.agent.tools.scheduled.ScheduledEventTool;
import io.breland.bbagent.server.agent.tools.search.ToolSearchAgentTool;
import io.breland.bbagent.server.agent.tools.wallart.WallartContactPhotos;
import io.breland.bbagent.server.agent.tools.wallart.WallartMcpAgentTool;
import io.breland.bbagent.server.agent.tools.website.GetWebsiteAccountLinkStatusAgentTool;
import io.breland.bbagent.server.agent.tools.website.LinkConversationSettingsAgentTool;
import io.breland.bbagent.server.agent.tools.website.LinkWebsiteAccountAgentTool;
import io.breland.bbagent.server.agent.transport.MessageTransport;
import io.breland.bbagent.server.agent.transport.MessageTransportRegistry;
import io.breland.bbagent.server.agent.transport.bb.BBHttpClientWrapper;
import io.breland.bbagent.server.feedback.FeedbackService;
import io.breland.bbagent.server.metrics.OperationalMetricsService;
import io.breland.bbagent.server.ratelimit.MessageResponseRateLimitService;
import io.breland.bbagent.server.website.WebsiteAccountService;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.apache.commons.lang3.StringUtils;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;

@Component
public final class AgentToolRegistry {
  private static final List<String> TOOL_REFERENCE_FIELDS =
      List.of(
          "toolName", "tool_name", "toolNames", "tool_names", "toolReferences", "tool_references");
  private static final Set<String> GROUP_ONLY_TOOLS =
      Set.of(
          RenameConversationAgentTool.TOOL_NAME,
          SetGroupIconAgentTool.TOOL_NAME,
          GetGroupIconAgentTool.TOOL_NAME,
          ConfigureGroupMemoryAgentTool.TOOL_NAME);
  private static final Set<String> DIRECT_ONLY_TOOLS =
      Set.of(ConfigureGroupCatchupAgentTool.TOOL_NAME);
  private static final Set<String> BLUEBUBBLES_ONLY_TOOLS =
      Set.of(
          LoadConversationImagesAgentTool.TOOL_NAME,
          GetContactPhotoAgentTool.TOOL_NAME,
          SearchConvoHistoryAgentTool.TOOL_NAME,
          CurrentConversationInfoAgentTool.TOOL_NAME,
          RenameConversationAgentTool.TOOL_NAME,
          SetGroupIconAgentTool.TOOL_NAME,
          GetGroupIconAgentTool.TOOL_NAME,
          ConfigureGroupMemoryAgentTool.TOOL_NAME,
          SendGiphyAgentTool.TOOL_NAME,
          GetThreadContextAgentTool.TOOL_NAME,
          SendPollAgentTool.TOOL_NAME,
          ReadPollAgentTool.TOOL_NAME);
  private static final Set<String> GCAL_TOOL_NAMES =
      Set.of(
          ListCalendarsAgentTool.TOOL_NAME,
          ListEventsAgentTool.TOOL_NAME,
          SearchEventsAgentTool.TOOL_NAME,
          GetEventAgentTool.TOOL_NAME,
          CreateEventAgentTool.TOOL_NAME,
          UpdateEventAgentTool.TOOL_NAME,
          DeleteEventAgentTool.TOOL_NAME,
          RespondToEventAgentTool.TOOL_NAME,
          GetFreebusyAgentTool.TOOL_NAME,
          ManageAccountsAgentTool.TOOL_NAME,
          ListColorsAgentTool.TOOL_NAME,
          GetCurrentTimeAgentTool.TOOL_NAME);
  private static final Set<String> WEBSITE_TOOL_NAMES =
      Set.of(
          LinkWebsiteAccountAgentTool.TOOL_NAME,
          LinkConversationSettingsAgentTool.TOOL_NAME,
          GetWebsiteAccountLinkStatusAgentTool.TOOL_NAME);
  private static final Set<String> ASSISTANT_TOOL_NAMES =
      Set.of(
          AssistantResponsivenessAgentTool.TOOL_NAME,
          AssistantNameAgentTool.TOOL_NAME,
          SetPreferredModelAgentTool.TOOL_NAME);
  private static final Set<String> SCHEDULED_TOOL_NAMES =
      Set.of(
          ScheduledEventTool.TOOL_NAME,
          ScheduledEventListTool.TOOL_NAME,
          ScheduledEventDeleteTool.TOOL_NAME);
  private static final Set<String> KUBERNETES_TOOL_NAMES =
      Set.of(KubernetesReadOnlyAgentTool.TOOL_NAME, KubernetesPodLogsAgentTool.TOOL_NAME);
  private static final String KUBERNETES_TOOL_ALLOWED_ACCOUNT_ID =
      "9f80c2a0-de6f-4c56-8027-29b1673bb0d5";

  private final Map<String, AgentTool> tools = new ConcurrentHashMap<>();
  private final MessageTransportRegistry transportRegistry;
  private final AgentProfileService profileService;
  private final ObjectMapper objectMapper;
  private final @Nullable WallartMcpAgentTool wallartMcpAgentTool;
  private final @Nullable GayodexAgentTools gayodexAgentTools;

  public AgentToolRegistry(
      BBHttpClientWrapper bbHttpClientWrapper,
      HindsightClient hindsightClient,
      GcalClient gcalClient,
      @Nullable WebsiteAccountService websiteAccountService,
      GiphyClient giphyClient,
      MessageTransportRegistry transportRegistry,
      ObjectMapper objectMapper,
      Supplier<OpenAIClient> openAiSupplier,
      @Nullable FeedbackService feedbackService,
      @Nullable MessageResponseRateLimitService messageResponseRateLimitService,
      CadenceWorkflowLauncher cadenceWorkflowLauncher,
      AgentProfileService profileService,
      @Nullable OperationalMetricsService operationalMetricsService,
      @Nullable ModelAccessService modelAccessService,
      @Nullable ConversationMemorySettingsService conversationMemorySettingsService,
      @Nullable MemoryScopeResolver memoryScopeResolver,
      @Nullable WallartMcpAgentTool wallartMcpAgentTool,
      @Nullable GayodexAgentTools gayodexAgentTools) {
    this.transportRegistry = transportRegistry;
    this.profileService = profileService;
    this.objectMapper = objectMapper;
    this.wallartMcpAgentTool = wallartMcpAgentTool;
    this.gayodexAgentTools = gayodexAgentTools;

    registerTool(new SendTextAgentTool());
    registerTool(new SendReactionAgentTool());
    registerTool(new SendPollAgentTool(bbHttpClientWrapper));
    registerTool(new ReadPollAgentTool(bbHttpClientWrapper));
    registerTool(new SearchConvoHistoryAgentTool(bbHttpClientWrapper));
    registerTool(new LoadConversationImagesAgentTool(bbHttpClientWrapper));
    registerTool(new CurrentConversationInfoAgentTool(bbHttpClientWrapper));
    registerTool(new RenameConversationAgentTool(bbHttpClientWrapper));
    registerTool(new SetGroupIconAgentTool(bbHttpClientWrapper, openAiSupplier));
    registerTool(new GetGroupIconAgentTool(bbHttpClientWrapper));
    registerTool(
        new GetContactPhotoAgentTool(
            bbHttpClientWrapper, new WallartContactPhotos(bbHttpClientWrapper)));
    registerTool(
        new SendGiphyAgentTool(
            bbHttpClientWrapper, giphyClient, openAiSupplier, operationalMetricsService));
    registerTool(new AssistantResponsivenessAgentTool());
    registerTool(new AssistantNameAgentTool());
    if (modelAccessService != null) {
      registerTool(new SetPreferredModelAgentTool(modelAccessService));
    }
    if (hindsightClient.isConfigured()) {
      new MemoryAgentTools(memoryScopeResolver).getTools().forEach(this::registerTool);
    }
    if (memoryScopeResolver != null) {
      registerTool(new GetGroupCatchupAgentTool(memoryScopeResolver));
      registerTool(new ConfigureGroupCatchupAgentTool(memoryScopeResolver));
    }
    if (conversationMemorySettingsService != null) {
      registerTool(new ConfigureGroupMemoryAgentTool(conversationMemorySettingsService));
    }
    if (feedbackService != null) {
      registerTool(new FeedbackAgentTool(feedbackService));
    }
    registerTool(new ListCalendarsAgentTool(gcalClient));
    registerTool(new ListEventsAgentTool(gcalClient));
    registerTool(new SearchEventsAgentTool(gcalClient));
    registerTool(new GetEventAgentTool(gcalClient));
    registerTool(new CreateEventAgentTool(gcalClient));
    registerTool(new UpdateEventAgentTool(gcalClient));
    registerTool(new DeleteEventAgentTool(gcalClient));
    registerTool(new RespondToEventAgentTool(gcalClient));
    registerTool(new GetFreebusyAgentTool(gcalClient));
    registerTool(new ManageAccountsAgentTool(gcalClient));
    registerTool(new ListColorsAgentTool(gcalClient));
    registerTool(new GetCurrentTimeAgentTool(gcalClient));
    if (websiteAccountService != null) {
      registerTool(new LinkWebsiteAccountAgentTool(websiteAccountService));
      registerTool(new LinkConversationSettingsAgentTool(websiteAccountService));
      registerTool(new GetWebsiteAccountLinkStatusAgentTool(websiteAccountService));
    }
    if (messageResponseRateLimitService != null) {
      registerTool(new GetUsageLimitsAgentTool(messageResponseRateLimitService));
    }
    registerTool(new KubernetesReadOnlyAgentTool(objectMapper));
    registerTool(new KubernetesPodLogsAgentTool(objectMapper));
    registerTool(new GetThreadContextAgentTool(bbHttpClientWrapper));
    registerTool(new ScheduledEventTool(cadenceWorkflowLauncher));
    registerTool(new ScheduledEventListTool(cadenceWorkflowLauncher));
    registerTool(new ScheduledEventDeleteTool(cadenceWorkflowLauncher));
    if (wallartMcpAgentTool != null) {
      wallartMcpAgentTool.getTools().forEach(this::registerTool);
    }
    registerTool(new ToolSearchAgentTool(objectMapper, this::toolIndexEntries));
    if (gayodexAgentTools != null) gayodexAgentTools.getTools().forEach(this::registerTool);
  }

  public List<AgentTool> toolsForModel(
      IncomingMessage message, List<ResponseInputItem> inputItems) {
    return toolsForModel(message, inputItems, List.of());
  }

  public List<AgentTool> toolsForModel(
      IncomingMessage message, List<ResponseInputItem> inputItems, List<String> preloadedNames) {
    Set<String> requested = new LinkedHashSet<>(preloadedNames);
    appendToolSearchReferences(requested, inputItems);
    requested.remove(ToolSearchAgentTool.TOOL_NAME);

    List<AgentTool> selected = new ArrayList<>();
    selected.add(tools.get(ToolSearchAgentTool.TOOL_NAME));
    requested.retainAll(tools.keySet());
    if (!requested.isEmpty()) {
      ToolAccess access = accessFor(message);
      for (String name : requested) {
        AgentTool tool = tools.get(name);
        if (shouldIncludeTool(tool, access)) selected.add(tool);
      }
    }
    return selected;
  }

  public List<AgentTool> availableTools(IncomingMessage message) {
    ToolAccess access = accessFor(message);
    return tools.values().stream()
        .filter(tool -> !ToolSearchAgentTool.TOOL_NAME.equals(tool.name()))
        .filter(tool -> shouldIncludeTool(tool, access))
        .toList();
  }

  public @Nullable AgentTool resolveTool(String toolName, IncomingMessage message) {
    AgentTool tool = tools.get(toolName);
    return tool != null && shouldIncludeTool(tool, accessFor(message)) ? tool : null;
  }

  private record ToolAccess(
      IncomingMessage message, MessageTransport transport, @Nullable String accountId) {}

  private ToolAccess accessFor(IncomingMessage message) {
    return new ToolAccess(
        message,
        transportRegistry.resolve(message),
        profileService.resolveOrCreateAccountId(message).orElse(null));
  }

  public String toolCategory(String toolName) {
    if (toolName == null || toolName.isBlank()) {
      return "other";
    }
    if (ToolSearchAgentTool.TOOL_NAME.equals(toolName)) {
      return "tool_search";
    }
    if (BLUEBUBBLES_ONLY_TOOLS.contains(toolName)
        || SendTextAgentTool.TOOL_NAME.equals(toolName)
        || SendReactionAgentTool.TOOL_NAME.equals(toolName)) {
      return "bluebubbles";
    }
    if (GCAL_TOOL_NAMES.contains(toolName)) {
      return "google_calendar";
    }
    if (WEBSITE_TOOL_NAMES.contains(toolName)) {
      return "website";
    }
    if (ASSISTANT_TOOL_NAMES.contains(toolName)) {
      return "assistant";
    }
    if (SCHEDULED_TOOL_NAMES.contains(toolName)) {
      return "scheduled";
    }
    if (KUBERNETES_TOOL_NAMES.contains(toolName)) {
      return "kubernetes";
    }
    if (WallartMcpAgentTool.TOOL_NAMES.contains(toolName)) {
      return "wallart";
    }
    if (GayodexAgentTools.TOOL_NAMES.contains(toolName)) return "gayodex";
    if (toolName.startsWith("memory_")
        || GetGroupCatchupAgentTool.TOOL_NAME.equals(toolName)
        || ConfigureGroupCatchupAgentTool.TOOL_NAME.equals(toolName)) {
      return "memory";
    }
    if (FeedbackAgentTool.TOOL_NAME.equals(toolName)) {
      return "feedback";
    }
    if (GetUsageLimitsAgentTool.TOOL_NAME.equals(toolName)) {
      return "limits";
    }
    return "other";
  }

  private boolean shouldIncludeTool(AgentTool tool, ToolAccess access) {
    IncomingMessage message = access.message();
    MessageTransport transport = access.transport();
    if (GayodexAgentTools.TOOL_NAMES.contains(tool.name()))
      return gayodexAgentTools != null && gayodexAgentTools.isAllowed(message);
    if (SendReactionAgentTool.TOOL_NAME.equals(tool.name())) {
      return transport.supportsReactions();
    }
    if (BLUEBUBBLES_ONLY_TOOLS.contains(tool.name())
        && !IncomingMessage.TRANSPORT_BLUEBUBBLES.equals(transport.id())) {
      return false;
    }
    if (GROUP_ONLY_TOOLS.contains(tool.name())) {
      return message != null && message.isGroup();
    }
    if (DIRECT_ONLY_TOOLS.contains(tool.name())) {
      return message != null && !message.isGroup();
    }
    if (KUBERNETES_TOOL_NAMES.contains(tool.name())) {
      return message != null
          && !message.isGroup()
          && KUBERNETES_TOOL_ALLOWED_ACCOUNT_ID.equals(access.accountId());
    }
    if (WallartMcpAgentTool.TOOL_NAMES.contains(tool.name())) {
      return wallartMcpAgentTool != null && wallartMcpAgentTool.isAllowed(message);
    }
    return true;
  }

  private List<ToolSearchAgentTool.ToolIndexEntry> toolIndexEntries(
      IncomingMessage message, @Nullable String categoryFilter) {
    String normalizedCategoryFilter = StringUtils.trimToNull(categoryFilter);
    return availableTools(message).stream()
        .filter(
            tool ->
                normalizedCategoryFilter == null
                    || toolCategory(tool.name()).equalsIgnoreCase(normalizedCategoryFilter))
        .map(
            tool ->
                new ToolSearchAgentTool.ToolIndexEntry(
                    tool.name(),
                    ToolSearchAgentTool.summaryFor(tool, toolCategory(tool.name()), objectMapper)))
        .toList();
  }

  private void appendToolSearchReferences(Set<String> names, List<ResponseInputItem> inputItems) {
    if (inputItems == null || inputItems.isEmpty()) return;
    Set<String> toolSearchCallIds = new LinkedHashSet<>();
    for (ResponseInputItem item : inputItems) {
      if (item != null
          && item.isFunctionCall()
          && ToolSearchAgentTool.TOOL_NAME.equals(item.asFunctionCall().name())) {
        toolSearchCallIds.add(item.asFunctionCall().callId());
      }
    }
    if (toolSearchCallIds.isEmpty()) return;
    for (ResponseInputItem item : inputItems) {
      if (item == null || !item.isFunctionCallOutput()) {
        continue;
      }
      ResponseInputItem.FunctionCallOutput output = item.asFunctionCallOutput();
      if (!toolSearchCallIds.contains(output.callId()) || !output.output().isString()) {
        continue;
      }
      try {
        appendToolNames(names, objectMapper.readTree(output.output().asString()));
      } catch (JsonProcessingException ignored) {
        // Ignore malformed search results without dropping earlier valid references.
      }
    }
  }

  private void appendToolNames(Set<String> toolNames, JsonNode node) {
    if (node == null || node.isNull()) {
      return;
    }
    if (node.isTextual() && StringUtils.isNotBlank(node.asText())) {
      toolNames.add(node.asText());
      return;
    }
    if (node.isArray()) {
      node.forEach(child -> appendToolNames(toolNames, child));
      return;
    }
    if (node.isObject()) {
      for (String field : TOOL_REFERENCE_FIELDS) {
        appendToolNames(toolNames, node.get(field));
      }
    }
  }

  private void registerTool(ToolProvider provider) {
    registerTool(provider.getTool());
  }

  private void registerTool(AgentTool tool) {
    if (tool == null || StringUtils.isBlank(tool.name())) {
      return;
    }
    tools.put(tool.name(), tool);
  }
}
