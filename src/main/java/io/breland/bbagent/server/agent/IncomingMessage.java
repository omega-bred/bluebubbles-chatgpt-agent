package io.breland.bbagent.server.agent;

import io.breland.bbagent.generated.bluebubblesclient.model.ApiV1ChatChatGuidMessageGet200ResponseDataInner;
import io.breland.bbagent.server.TimeSupport;
import io.breland.bbagent.server.agent.cadence.models.IncomingAttachment;
import io.breland.bbagent.server.agent.transport.bb.BlueBubblesChats;
import java.time.Instant;
import java.util.List;
import org.apache.commons.lang3.StringUtils;

public record IncomingMessage(
    String transport,
    String chatGuid,
    String messageGuid,
    String threadOriginatorGuid,
    String text,
    Boolean fromMe,
    String service,
    String sender,
    boolean isGroup,
    Instant timestamp,
    List<IncomingAttachment> attachments,
    String balloonBundleId,
    String associatedMessageGuid,
    String replyToGuid,
    boolean isSystemMessage,
    boolean verifiedBlueBubblesInbound) {

  // Internal provenance only: constructors/history/scheduled messages default to unverified.
  public IncomingMessage(
      String transport,
      String chatGuid,
      String messageGuid,
      String threadOriginatorGuid,
      String text,
      Boolean fromMe,
      String service,
      String sender,
      boolean isGroup,
      Instant timestamp,
      List<IncomingAttachment> attachments,
      String balloonBundleId,
      String associatedMessageGuid,
      String replyToGuid,
      boolean isSystemMessage) {
    this(
        transport,
        chatGuid,
        messageGuid,
        threadOriginatorGuid,
        text,
        fromMe,
        service,
        sender,
        isGroup,
        timestamp,
        attachments,
        balloonBundleId,
        associatedMessageGuid,
        replyToGuid,
        isSystemMessage,
        false);
  }

  public IncomingMessage withVerifiedBlueBubblesInbound(
      List<IncomingAttachment> verifiedAttachments) {
    return copyWith(threadOriginatorGuid, text, verifiedAttachments, true);
  }

  public static final String TRANSPORT_BLUEBUBBLES = "bluebubbles";
  public static final String TRANSPORT_LXMF = "lxmf";
  public static final String METRIC_TRANSPORT_IMESSAGE = "imessage";

  public IncomingMessage(
      String transport,
      String chatGuid,
      String messageGuid,
      String threadOriginatorGuid,
      String text,
      Boolean fromMe,
      String service,
      String sender,
      boolean isGroup,
      Instant timestamp,
      List<IncomingAttachment> attachments,
      boolean isSystemMessage) {
    this(
        transport,
        chatGuid,
        messageGuid,
        threadOriginatorGuid,
        text,
        fromMe,
        service,
        sender,
        isGroup,
        timestamp,
        attachments,
        null,
        null,
        null,
        isSystemMessage);
  }

  public IncomingMessage(
      String chatGuid,
      String messageGuid,
      String threadOriginatorGuid,
      String text,
      Boolean fromMe,
      String service,
      String sender,
      boolean isGroup,
      Instant timestamp,
      List<IncomingAttachment> attachments,
      boolean isSystemMessage) {
    this(
        TRANSPORT_BLUEBUBBLES,
        chatGuid,
        messageGuid,
        threadOriginatorGuid,
        text,
        fromMe,
        service,
        sender,
        isGroup,
        timestamp,
        attachments,
        isSystemMessage);
  }

  public static IncomingMessage create(ApiV1ChatChatGuidMessageGet200ResponseDataInner message) {
    if (message == null) {
      return null;
    }
    var chats = message.getChats();
    String chatGuid =
        chats == null || chats.isEmpty() || chats.getFirst() == null
            ? null
            : chats.getFirst().getGuid();
    String sender = message.getHandle() == null ? null : message.getHandle().getAddress();
    return new IncomingMessage(
        TRANSPORT_BLUEBUBBLES,
        chatGuid,
        message.getGuid(),
        null,
        message.getText(),
        message.getIsFromMe(),
        BBMessageAgent.IMESSAGE_SERVICE,
        sender,
        BlueBubblesChats.isGroup(message),
        TimeSupport.epochSecondsOrMillisOrNow(message.getDateCreated()),
        List.of(),
        message.getBalloonBundleId(),
        message.getAssociatedMessageGuid(),
        null,
        Boolean.TRUE.equals(message.getIsSystemMessage())
            || Boolean.TRUE.equals(message.getIsServiceMessage()));
  }

  public static String transportPrefix(String transport, String id) {
    if (StringUtils.isAnyBlank(id, transport)) {
      return id;
    }
    String prefix = transport + ":";
    return id.startsWith(prefix) ? id : prefix + id;
  }

  public static String stripTransportPrefix(String id) {
    if (id == null || id.isBlank()) {
      return id;
    }
    int index = id.indexOf(':');
    if (index <= 0 || index >= id.length() - 1) {
      return id;
    }
    return id.substring(index + 1);
  }

  public static String chatGuidOrNull(IncomingMessage message) {
    return message == null ? null : StringUtils.defaultIfBlank(message.chatGuid(), null);
  }

  public String transportOrDefault() {
    return StringUtils.defaultIfBlank(transport, TRANSPORT_BLUEBUBBLES);
  }

  public boolean isBlueBubblesTransport() {
    return TRANSPORT_BLUEBUBBLES.equalsIgnoreCase(transportOrDefault());
  }

  public boolean isLxmfTransport() {
    return TRANSPORT_LXMF.equalsIgnoreCase(transportOrDefault());
  }

  public String metricTransport() {
    if (isLxmfTransport()) {
      return TRANSPORT_LXMF;
    }
    if (isBlueBubblesTransport()) {
      return METRIC_TRANSPORT_IMESSAGE;
    }
    return transportOrDefault();
  }

  public IncomingMessage withText(String newText) {
    return copyWith(threadOriginatorGuid, newText, attachments, verifiedBlueBubblesInbound);
  }

  public IncomingMessage withThreadOriginatorGuid(String newThreadOriginatorGuid) {
    return copyWith(newThreadOriginatorGuid, text, attachments, verifiedBlueBubblesInbound);
  }

  public String computeMessageFingerprint() {
    if (StringUtils.isNotBlank(messageGuid)) {
      return "guid:" + messageGuid;
    }
    long millis = timestamp == null ? 0L : timestamp.toEpochMilli();
    int attachmentCount = attachments == null ? 0 : attachments.size();
    return StringUtils.defaultString(sender)
        + "|"
        + StringUtils.defaultString(text)
        + "|"
        + millis
        + "|"
        + attachmentCount;
  }

  public String summaryForHistory() {
    StringBuilder builder = new StringBuilder();
    if (StringUtils.isNotBlank(messageGuid)) {
      builder.append("[messageGuid=").append(messageGuid).append("] ");
    }
    if (!Boolean.TRUE.equals(fromMe) && StringUtils.isNotBlank(sender)) {
      builder.append(sender).append(": ");
    }
    builder.append(StringUtils.defaultIfBlank(text, "[no text]"));
    appendAttachmentSummary(builder);
    return builder.toString();
  }

  public String metadataForHistory() {
    StringBuilder builder = new StringBuilder();
    if (StringUtils.isNotBlank(messageGuid)) {
      builder.append("[messageGuid=").append(messageGuid).append("]");
    }
    appendAttachmentSummary(builder);
    return builder.toString().trim();
  }

  private void appendAttachmentSummary(StringBuilder builder) {
    if (attachments != null && !attachments.isEmpty()) {
      long imageCount = IncomingAttachment.imageCandidates(attachments).count();
      if (imageCount > 0) {
        builder.append(" [").append(imageCount).append(" image(s)]");
      }
      for (IncomingAttachment attachment : attachments) {
        if (attachment == null) continue;
        builder
            .append(" [attachmentGuid=")
            .append(attachment.guid())
            .append(" filename=")
            .append(attachment.filename())
            .append(" mimeType=")
            .append(attachment.mimeType())
            .append("]");
      }
    }
  }

  public IncomingMessage withAttachments(List<IncomingAttachment> newAttachments) {
    return copyWith(threadOriginatorGuid, text, newAttachments, false);
  }

  private IncomingMessage copyWith(
      String threadOriginatorGuid,
      String text,
      List<IncomingAttachment> attachments,
      boolean verifiedBlueBubblesInbound) {
    return new IncomingMessage(
        transport,
        chatGuid,
        messageGuid,
        threadOriginatorGuid,
        text,
        fromMe,
        service,
        sender,
        isGroup,
        timestamp,
        attachments,
        balloonBundleId,
        associatedMessageGuid,
        replyToGuid,
        isSystemMessage,
        verifiedBlueBubblesInbound);
  }
}
