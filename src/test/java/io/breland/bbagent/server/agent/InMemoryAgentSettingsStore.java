package io.breland.bbagent.server.agent;

import io.breland.bbagent.server.agent.profile.AgentSettingsStore;
import io.breland.bbagent.server.agent.profile.AssistantResponsiveness;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

final class InMemoryAgentSettingsStore implements AgentSettingsStore {
  private final Map<String, AssistantResponsiveness> responsivenessByChat =
      new ConcurrentHashMap<>();
  private final Map<String, String> globalNames = new ConcurrentHashMap<>();

  @Override
  public Optional<AssistantResponsiveness> findAssistantResponsiveness(String chatGuid) {
    return Optional.ofNullable(responsivenessByChat.get(chatGuid));
  }

  @Override
  public void saveAssistantResponsiveness(String chatGuid, AssistantResponsiveness value) {
    responsivenessByChat.put(chatGuid, value);
  }

  @Override
  public void deleteAssistantResponsiveness(String chatGuid) {
    responsivenessByChat.remove(chatGuid);
  }

  @Override
  public Optional<String> findGlobalName(String sender) {
    return Optional.ofNullable(globalNames.get(sender));
  }

  @Override
  public void saveGlobalName(String sender, String name) {
    globalNames.put(sender, name);
  }

  @Override
  public void deleteGlobalName(String sender) {
    globalNames.remove(sender);
  }
}
