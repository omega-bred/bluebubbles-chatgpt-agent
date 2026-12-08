package io.breland.bbagent.server.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class IncomingMessageTest {

  @ParameterizedTest
  @CsvSource({"iMessage;+;user-1, true", "iMessage;+;chat123, false", "iMessage;+;user-1, false"})
  void groupFlagIsIndependentOfChatGuid(String chatGuid, boolean group) {
    IncomingMessage message = blueBubblesMessage(chatGuid, group);

    assertEquals(group, message.isGroup());
    assertFalse(message.verifiedBlueBubblesInbound());
    assertEquals(IncomingMessage.METRIC_TRANSPORT_IMESSAGE, message.metricTransport());
  }

  @Test
  void metricTransportPreservesLxmf() {
    IncomingMessage lxmf =
        new IncomingMessage(
            IncomingMessage.TRANSPORT_LXMF,
            "lxmf:abc",
            "msg-2",
            null,
            "hello",
            false,
            "LXMF",
            "abc",
            false,
            Instant.EPOCH,
            List.of(),
            false);

    assertEquals(IncomingMessage.TRANSPORT_LXMF, lxmf.metricTransport());
    assertFalse(lxmf.verifiedBlueBubblesInbound());
  }

  @Test
  void chatGuidOrNullRequiresNonBlankChatGuid() {
    IncomingMessage message = blueBubblesMessage(" chat-guid ", false);

    assertEquals(" chat-guid ", IncomingMessage.chatGuidOrNull(message));
    assertNull(IncomingMessage.chatGuidOrNull(null));
    assertNull(IncomingMessage.chatGuidOrNull(blueBubblesMessage(" ", false)));
  }

  private static IncomingMessage blueBubblesMessage(String chatGuid, boolean group) {
    return new IncomingMessage(
        chatGuid,
        "msg-1",
        null,
        "hello",
        false,
        "iMessage",
        "Alice",
        group,
        Instant.EPOCH,
        List.of(),
        false);
  }
}
