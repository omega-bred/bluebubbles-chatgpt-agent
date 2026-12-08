package io.breland.bbagent.server.agent.account;

import io.breland.bbagent.server.agent.IncomingMessage;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;

public final class AgentAccountIdentifiers {
  public static final String IMESSAGE_EMAIL = "imessage_email";
  public static final String IMESSAGE_PHONE = "imessage_phone";
  public static final String LXMF_ADDRESS = "lxmf_address";

  private static final Pattern NON_DIGITS = Pattern.compile("\\D+");
  private static final Pattern WHITESPACE = Pattern.compile("\\s+");

  private AgentAccountIdentifiers() {}

  public static Optional<NormalizedIdentifier> normalizeMessageIdentity(
      String transport, String identifier) {
    String clean = cleanIdentifier(identifier);
    if (clean.isBlank()) {
      return Optional.empty();
    }
    if (IncomingMessage.TRANSPORT_LXMF.equalsIgnoreCase(StringUtils.trim(transport))) {
      return Optional.of(new NormalizedIdentifier(LXMF_ADDRESS, compact(clean)));
    }
    if (!clean.contains("@")) {
      var phone = normalizePhone(clean);
      if (phone.isPresent()) return phone;
    }
    return Optional.of(new NormalizedIdentifier(IMESSAGE_EMAIL, compact(clean)));
  }

  public static Optional<NormalizedIdentifier> normalizeByType(String type, String identifier) {
    String clean = cleanIdentifier(identifier);
    if (type == null || clean.isBlank()) {
      return Optional.empty();
    }
    return switch (type) {
      case IMESSAGE_EMAIL, LXMF_ADDRESS ->
          Optional.of(new NormalizedIdentifier(type, compact(clean)));
      case IMESSAGE_PHONE -> normalizePhone(clean);
      default -> Optional.empty();
    };
  }

  private static String cleanIdentifier(String value) {
    return StringUtils.trimToEmpty(stripAddressScheme(value)).toLowerCase(Locale.ROOT);
  }

  public static boolean equivalent(String left, String right) {
    Optional<NormalizedIdentifier> normalizedLeft =
        normalizeMessageIdentity(IncomingMessage.TRANSPORT_BLUEBUBBLES, left);
    return normalizedLeft.isPresent()
        && normalizedLeft.equals(
            normalizeMessageIdentity(IncomingMessage.TRANSPORT_BLUEBUBBLES, right));
  }

  public static String stripAddressScheme(String value) {
    if (value == null) {
      return null;
    }
    String clean = value.trim();
    String withoutMailto = Strings.CI.removeStart(clean, "mailto:");
    if (!withoutMailto.equals(clean)) {
      return withoutMailto;
    }
    return Strings.CI.removeStart(clean, "tel:");
  }

  private static Optional<NormalizedIdentifier> normalizePhone(String value) {
    String digits = NON_DIGITS.matcher(value).replaceAll("");
    if (digits.length() < 7) {
      return Optional.empty();
    }
    String prefix = digits.length() == 10 ? "+1" : "+";
    return Optional.of(new NormalizedIdentifier(IMESSAGE_PHONE, prefix + digits));
  }

  private static String compact(String value) {
    return WHITESPACE.matcher(value).replaceAll("");
  }

  public record NormalizedIdentifier(String type, String value) {}
}
