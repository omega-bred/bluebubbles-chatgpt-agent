package io.breland.bbagent.server.agent.tools.wallart;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.breland.bbagent.server.agent.ChatImage;
import io.breland.bbagent.server.agent.IncomingMessage;
import io.breland.bbagent.server.agent.account.AgentAccountIdentifiers;
import io.breland.bbagent.server.agent.cadence.models.IncomingAttachment;
import io.breland.bbagent.server.agent.transport.bb.BBHttpClientWrapper;
import io.breland.bbagent.server.agent.transport.bb.BlueBubblesChats;
import io.breland.bbagent.server.agent.transport.bb.TemporaryAttachment;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

/** Resolve conversation-scoped references outside model arguments and workflow history. */
@Component
@RequiredArgsConstructor
public class WallartImageInputs {
  static final int MAX_REFERENCES = 16;
  private static final int MAX_DESCRIPTION_LENGTH = 500;
  private final BBHttpClientWrapper blueBubbles;
  private final WallartMcpClient client;
  private final ObjectMapper mapper;
  private final WallartContactPhotos contactPhotos;

  public record ImageReference(
      String source, Integer index, String messageGuid, String description, String participant) {
    private void requireNoSelectors() {
      if (index != null
          || StringUtils.isNotBlank(messageGuid)
          || StringUtils.isNotBlank(participant)) {
        throw new IllegalArgumentException(
            source + " does not accept an index, messageGuid or participant.");
      }
    }
  }

  public List<Map<String, Object>> resolve(
      IncomingMessage message, List<ImageReference> references) {
    if (references == null || references.isEmpty() || references.size() > MAX_REFERENCES) {
      throw new IllegalArgumentException("Provide between 1 and 16 image references.");
    }
    List<WallartContactPhotos.Photo> contacts =
        references.stream()
                .anyMatch(
                    reference ->
                        reference != null
                            && ("contact_photo".equals(reference.source())
                                || "all_contact_photos".equals(reference.source())))
            ? contactPhotos.resolve(message)
            : List.of();
    List<ImageReference> expanded = new ArrayList<>();
    for (ImageReference reference : references) {
      if (reference != null && "all_contact_photos".equals(reference.source())) {
        reference.requireNoSelectors();
        for (var contact : contacts)
          expanded.add(
              new ImageReference(
                  "contact_photo", null, null, reference.description(), contact.participant()));
      } else expanded.add(reference);
    }
    if (expanded.isEmpty() || expanded.size() > MAX_REFERENCES)
      throw new IllegalArgumentException(
          "The composition must contain 1 to 16 images after expanding contact photos. Select fewer people or attach a combined reference.");
    references = expanded;
    List<String> missing = new ArrayList<>();
    for (ImageReference reference : references) {
      if (reference != null && "contact_photo".equals(reference.source())) {
        var photo = contact(contacts, reference.participant());
        if (photo.image() == null) missing.add(photo.name() + " (" + photo.status() + ")");
      }
    }
    if (!missing.isEmpty())
      throw new IllegalArgumentException(
          "Contact photos are unavailable for: "
              + String.join(", ", missing)
              + ". Ask for their photo attachments or explicit instructions to omit them; do not claim everyone is included.");
    Map<String, List<IncomingAttachment>> messages = new HashMap<>();
    ChatImage currentArt = null;
    ChatImage groupIcon = null;
    List<Map<String, Object>> images = new ArrayList<>();
    long total = 0;
    for (ImageReference reference : references) {
      if (reference == null
          || (reference.description() != null
              && reference.description().length() > MAX_DESCRIPTION_LENGTH)) {
        throw new IllegalArgumentException(
            "Each image needs a reference and a description of at most 500 characters.");
      }
      ChatImage image;
      String description = reference.description();
      if ("contact_photo".equals(reference.source())) {
        if (reference.index() != null || StringUtils.isNotBlank(reference.messageGuid())) {
          throw new IllegalArgumentException(
              "contact_photo uses participant, not an index or messageGuid.");
        }
        var photo = contact(contacts, reference.participant());
        image = photo.image();
        description =
            StringUtils.isBlank(description) ? photo.name() : photo.name() + ": " + description;
        description = StringUtils.left(description, MAX_DESCRIPTION_LENGTH);
      } else if ("group_icon".equals(reference.source())) {
        reference.requireNoSelectors();
        if (message == null
            || !message.isGroup()
            || !message.isBlueBubblesTransport()
            || StringUtils.isBlank(IncomingMessage.chatGuidOrNull(message))) {
          throw new IllegalArgumentException(
              "group_icon is only available in the current BlueChat group.");
        }
        if (groupIcon == null) {
          byte[] bytes =
              blueBubbles
                  .getConversationIcon(message.chatGuid())
                  .orElseThrow(
                      () ->
                          new IllegalArgumentException(
                              "This group's photo is unavailable on the BlueBubbles server. Ask for a photo attachment."));
          groupIcon = ChatImage.normalizePhoto(bytes);
        }
        image = groupIcon;
      } else if ("current_art".equals(reference.source())) {
        reference.requireNoSelectors();
        if (currentArt == null) {
          var content = client.getCurrentArt();
          currentArt = ChatImage.decodePngOrJpeg(content.data());
        }
        image = currentArt;
      } else if ("attachment".equals(reference.source())) {
        if (StringUtils.isNotBlank(reference.participant()))
          throw new IllegalArgumentException("attachment does not accept participant.");
        String messageGuid = StringUtils.trimToNull(reference.messageGuid());
        if (messageGuid == null) {
          messageGuid = message.messageGuid();
          if (message.attachments() == null || message.attachments().isEmpty()) {
            messageGuid =
                StringUtils.firstNonBlank(
                    message.replyToGuid(), message.threadOriginatorGuid(), messageGuid);
          }
        }
        List<IncomingAttachment> attachments =
            messages.computeIfAbsent(messageGuid, guid -> attachments(message, guid));
        int index = reference.index() == null ? 1 : reference.index();
        if (index < 1 || index > attachments.size()) {
          throw new IllegalArgumentException(
              "Image index is unavailable. Attach the photo with your prompt, reply to its message, or select its messageGuid from this conversation.");
        }
        image = load(attachments.get(index - 1));
      } else {
        throw new IllegalArgumentException(
            "Image source must be attachment, current_art, group_icon, contact_photo or all_contact_photos.");
      }
      total += image.bytes().length;
      if (total > ChatImage.MAX_TOTAL_BYTES) {
        throw new IllegalArgumentException("Reference images must total at most 20 MiB.");
      }
      Map<String, Object> input = new LinkedHashMap<>();
      input.put("data", image.base64());
      input.put("mime_type", image.mimeType());
      if (StringUtils.isNotBlank(description)) input.put("description", description);
      images.add(input);
    }
    return images;
  }

  public List<Map<String, Object>> contactPhotoSummaries(IncomingMessage message) {
    return contactPhotos.resolve(message).stream()
        .map(WallartContactPhotos.Photo::summary)
        .toList();
  }

  private static WallartContactPhotos.Photo contact(
      List<WallartContactPhotos.Photo> photos, String participant) {
    return photos.stream()
        .filter(photo -> AgentAccountIdentifiers.equivalent(photo.participant(), participant))
        .findFirst()
        .orElseThrow(
            () ->
                new IllegalArgumentException(
                    "Select a participant returned by listWallartContactPhotos for this conversation."));
  }

  private List<IncomingAttachment> attachments(IncomingMessage incoming, String messageGuid) {
    List<IncomingAttachment> attachments;
    if (Objects.equals(incoming.messageGuid(), messageGuid)) {
      attachments = incoming.attachments();
    } else {
      var message = blueBubbles.getMessage(messageGuid);
      if (BlueBubblesChats.findChat(message, incoming.chatGuid(), incoming.service()).isEmpty()) {
        throw new IllegalArgumentException(
            "The selected image message is not in this conversation.");
      }
      attachments =
          message.getAttachments() == null
              ? List.of()
              : message.getAttachments().stream()
                  .map(value -> IncomingAttachment.fromStoredAttachment(value, mapper))
                  .toList();
    }
    return IncomingAttachment.imageCandidates(attachments).toList();
  }

  private ChatImage load(IncomingAttachment attachment) {
    // BlueBubbles original=0 converts iPhone HEIC attachments. Inspect downloaded bytes,
    // since the webhook MIME type still describes the original HEIC.
    if (StringUtils.isNotBlank(attachment.guid())) {
      Path path = blueBubbles.getAttachment(attachment.guid());
      if (path == null)
        throw new IllegalArgumentException("Unable to download the selected image.");
      try (var download = new TemporaryAttachment(path)) {
        byte[] bytes =
            download
                .readWithinLimit(ChatImage.MAX_BYTES)
                .orElseThrow(
                    () -> new IllegalArgumentException("Each image must be at most 10 MiB."));
        return ChatImage.wallartAttachment(bytes);
      } catch (IOException e) {
        throw new IllegalStateException("Unable to read the selected image", e);
      }
    }
    if (StringUtils.isNotBlank(attachment.base64()))
      return ChatImage.decodeWallartAttachment(attachment.base64());
    String dataUrl = attachment.dataUrl();
    if (dataUrl != null && dataUrl.startsWith("data:image/") && dataUrl.contains(";base64,")) {
      return ChatImage.decodeWallartAttachment(StringUtils.substringAfter(dataUrl, ";base64,"));
    }
    throw new IllegalArgumentException(
        "The selected image has no downloadable attachment. Attach a PNG or JPEG photo.");
  }
}
