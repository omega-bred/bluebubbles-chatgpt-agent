package io.breland.bbagent.server.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.breland.bbagent.generated.bluebubblesclient.model.Message;
import io.breland.bbagent.server.agent.transport.bb.BBHttpClientWrapper;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.OS;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
@DisabledOnOs(OS.LINUX)
@Tag("live")
class BBClientTest {
  private static final String HISTORY_CHAT = "any;+;chat293505621450166166";
  private static final String MUTABLE_GROUP = "BBAGENT_MUTABLE_TEST_GROUP_GUID";
  private static final String GROUP_ICON = "BBAGENT_TEST_GROUP_ICON";

  @Autowired private BBHttpClientWrapper client;

  @Test
  void testGetHistory() {
    assertThat(client.getMessagesInChat(HISTORY_CHAT)).isNotNull();
  }

  @Test
  @EnabledIfEnvironmentVariable(named = MUTABLE_GROUP, matches = ".+;\\+;.+")
  @EnabledIfEnvironmentVariable(named = GROUP_ICON, matches = ".+")
  void updateGroupIcon() {
    assertThat(
            client.setConversationIcon(
                System.getenv(MUTABLE_GROUP), Path.of(System.getenv(GROUP_ICON))))
        .isTrue();
  }

  @Test
  @EnabledIfEnvironmentVariable(named = MUTABLE_GROUP, matches = ".+;\\+;.+")
  void testRename() {
    String chatGuid = System.getenv(MUTABLE_GROUP);
    String newName = UUID.randomUUID().toString();
    assertThat(client.renameConversation(chatGuid, newName)).isTrue();
    assertThat(client.getConversationInfo(chatGuid).getDisplayName()).isEqualTo(newName);
  }

  @Test
  void testGetAccount() {
    assertThat(client.getAccount()).isNotNull();
  }

  @Test
  void testGetMessage() {
    assertThat(client.getMessage("6415C258-CAF7-45B1-99F6-1ED174764021")).isNotNull();
  }

  @Test
  void testConvoSearch() {
    String query = "JD";
    assertThat(client.searchConversationHistory(HISTORY_CHAT, query, null, null))
        .isNotEmpty()
        .extracting(Message::getText)
        .allSatisfy(text -> assertThat(text).containsIgnoringCase(query));
  }
}
