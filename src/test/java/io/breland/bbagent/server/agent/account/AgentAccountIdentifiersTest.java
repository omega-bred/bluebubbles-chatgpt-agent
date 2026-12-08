package io.breland.bbagent.server.agent.account;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.breland.bbagent.server.agent.IncomingMessage;
import org.junit.jupiter.api.Test;

class AgentAccountIdentifiersTest {

  @Test
  void normalizesImessagePhoneToE164LikeValue() {
    var normalized =
        AgentAccountIdentifiers.normalizeMessageIdentity(
                IncomingMessage.TRANSPORT_BLUEBUBBLES, "(555) 123-4567")
            .orElseThrow();

    assertEquals(AgentAccountIdentifiers.IMESSAGE_PHONE, normalized.type());
    assertEquals("+15551234567", normalized.value());
  }

  @Test
  void normalizesImessageEmailLowercase() {
    var normalized =
        AgentAccountIdentifiers.normalizeMessageIdentity(
                IncomingMessage.TRANSPORT_BLUEBUBBLES, "Mailto:Alice@Example.COM ")
            .orElseThrow();

    assertEquals(AgentAccountIdentifiers.IMESSAGE_EMAIL, normalized.type());
    assertEquals("alice@example.com", normalized.value());
  }

  @Test
  void normalizesLxmfAddressSeparatelyFromImessageHandles() {
    var normalized =
        AgentAccountIdentifiers.normalizeMessageIdentity(IncomingMessage.TRANSPORT_LXMF, " ABC123 ")
            .orElseThrow();

    assertEquals(AgentAccountIdentifiers.LXMF_ADDRESS, normalized.type());
    assertEquals("abc123", normalized.value());
  }

  @Test
  void comparesOnlyResolvedIdentitiesAndKeepsExplicitPhoneParsingStrict() {
    assertTrue(AgentAccountIdentifiers.equivalent("tel:+1 555 123 4567", "5551234567"));
    assertTrue(
        AgentAccountIdentifiers.equivalent("MAILTO: 1234567@Example.COM", "1234567@example.com"));
    assertFalse(AgentAccountIdentifiers.equivalent(" ", null));
    assertFalse(AgentAccountIdentifiers.equivalent("1234567@example.com", "1234567"));
    assertTrue(
        AgentAccountIdentifiers.normalizeByType(AgentAccountIdentifiers.IMESSAGE_PHONE, "123")
            .isEmpty());
    assertEquals(
        AgentAccountIdentifiers.IMESSAGE_EMAIL,
        AgentAccountIdentifiers.normalizeMessageIdentity(null, "123").orElseThrow().type());
  }
}
