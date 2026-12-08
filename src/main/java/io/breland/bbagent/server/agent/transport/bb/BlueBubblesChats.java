package io.breland.bbagent.server.agent.transport.bb;

import io.breland.bbagent.generated.bluebubblesclient.model.ApiV1ChatChatGuidMessageGet200ResponseDataInner;
import io.breland.bbagent.generated.bluebubblesclient.model.Chat;
import io.breland.bbagent.generated.bluebubblesclient.model.Message;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.apache.commons.lang3.StringUtils;

/** Matches stored conversations and derives group status from BlueBubbles metadata. */
public final class BlueBubblesChats {
  private BlueBubblesChats() {}

  public static Optional<Chat> findChat(Message message, String chatGuid, String service) {
    if (message == null || message.getChats() == null || StringUtils.isBlank(chatGuid)) {
      return Optional.empty();
    }
    String expected = BBHttpClientWrapper.normalizeDirectAnyChatGuid(chatGuid, service);
    return message.getChats().stream()
        .filter(Objects::nonNull)
        .filter(
            chat ->
                expected.equals(
                    BBHttpClientWrapper.normalizeDirectAnyChatGuid(chat.getGuid(), service)))
        .findFirst();
  }

  public static Optional<Boolean> groupFromParticipants(Chat chat) {
    return chat == null ? Optional.empty() : groupFromParticipants(chat.getParticipants());
  }

  private static Optional<Boolean> groupFromParticipants(List<?> participants) {
    return participants == null || participants.isEmpty()
        ? Optional.empty()
        : Optional.of(participants.size() > 1);
  }

  public static boolean isGroup(ApiV1ChatChatGuidMessageGet200ResponseDataInner history) {
    if (history == null) return false;
    var chats = history.getChats();
    if (chats != null) {
      for (var chat : chats) {
        if (chat == null) continue;
        var result = groupFromParticipants(chat.getParticipants());
        if (result.isPresent()) return result.get();
      }
    }
    return hasGroupMetadata(chats, history.getGroupTitle());
  }

  public static boolean hasGroupMetadata(List<?> chats, String groupTitle) {
    return (chats != null && chats.size() > 1) || StringUtils.isNotBlank(groupTitle);
  }
}
