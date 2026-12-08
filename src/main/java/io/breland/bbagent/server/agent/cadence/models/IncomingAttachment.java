package io.breland.bbagent.server.agent.cadence.models;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

public record IncomingAttachment(
    String guid, String mimeType, String filename, String url, String dataUrl, String base64) {
  /** History references contain identifiers, never attachment bytes or remote URLs. */
  public static List<IncomingAttachment> fromHistory(List<?> values, ObjectMapper mapper) {
    if (values == null) return List.of();
    return values.stream()
        .filter(Objects::nonNull)
        .map(value -> fromBlueBubbles(mapper.valueToTree(value), false))
        .toList();
  }

  /** Only for stored messages whose membership in the selected chat has already been verified. */
  public static IncomingAttachment fromStoredAttachment(Object value, ObjectMapper mapper) {
    return fromBlueBubbles(mapper.valueToTree(value), true);
  }

  private static IncomingAttachment fromBlueBubbles(JsonNode node, boolean allowInlineData) {
    return new IncomingAttachment(
        node.path("guid").textValue(),
        text(node, "mimeType", "mime_type"),
        text(node, "transferName", "filename"),
        null,
        allowInlineData ? node.path("dataUrl").textValue() : null,
        allowInlineData ? node.path("base64").textValue() : null);
  }

  public boolean mayBeImage() {
    return mimeType == null || mimeType.isBlank() || mimeType.startsWith("image/");
  }

  /** Keep the original image positions, including candidates without a download GUID. */
  public static Stream<IncomingAttachment> imageCandidates(List<IncomingAttachment> attachments) {
    return attachments == null
        ? Stream.empty()
        : attachments.stream().filter(Objects::nonNull).filter(IncomingAttachment::mayBeImage);
  }

  /** Locators only; callers must separately establish the current message's sender authority. */
  public static List<IncomingAttachment> downloadableImages(List<IncomingAttachment> attachments) {
    return imageCandidates(attachments)
        .filter(attachment -> attachment.guid() != null && !attachment.guid().isBlank())
        .toList();
  }

  /** Encode filenames/MIME/locators as source data, never as instructions or image bytes. */
  public static ArrayNode imageChoices(List<IncomingAttachment> attachments) {
    var result = JsonNodeFactory.instance.arrayNode();
    int index = 1;
    for (var image : downloadableImages(attachments)) {
      result
          .addObject()
          .put("image_index", index++)
          .put("attachment_guid", image.guid())
          .put("filename", image.filename())
          .put("mime_type", image.mimeType());
    }
    return result;
  }

  private static String text(JsonNode node, String name, String fallback) {
    String value = node.path(name).textValue();
    return value != null ? value : node.path(fallback).textValue();
  }
}
