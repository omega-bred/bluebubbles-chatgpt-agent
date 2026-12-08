package io.breland.bbagent.server.agent.tools.bb;

import static io.breland.bbagent.server.agent.tools.JsonSchemaUtilities.jsonSchema;

import com.openai.client.OpenAIClient;
import com.openai.models.images.Image;
import com.openai.models.images.ImageGenerateParams;
import com.openai.models.images.ImagesResponse;
import io.breland.bbagent.server.agent.IncomingMessage;
import io.breland.bbagent.server.agent.tools.AgentTool;
import io.breland.bbagent.server.agent.tools.ToolProvider;
import io.breland.bbagent.server.agent.transport.bb.BBHttpClientWrapper;
import io.breland.bbagent.server.agent.transport.bb.TemporaryAttachment;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;

@RequiredArgsConstructor
public class SetGroupIconAgentTool implements ToolProvider {
  public static final String TOOL_NAME = "set_group_icon";
  private final BBHttpClientWrapper bbHttpClientWrapper;
  private final Supplier<OpenAIClient> openAiSupplier;

  @Schema(description = "Generate an image from a prompt and set it as the group icon.")
  public record SetGroupIconRequest(
      @Schema(
              description = "Prompt to generate the icon image.",
              requiredMode = Schema.RequiredMode.REQUIRED)
          String prompt) {}

  public AgentTool getTool() {
    return new AgentTool(
        TOOL_NAME,
        "Generate an image from a prompt and set it as the current group icon.",
        jsonSchema(SetGroupIconRequest.class),
        false,
        (context, args) -> {
          IncomingMessage message = context.message();
          String chatGuid = IncomingMessage.chatGuidOrNull(message);
          if (chatGuid == null) {
            return "no chat";
          }
          if (!message.isGroup()) {
            return "not group";
          }
          SetGroupIconRequest request =
              context.getMapper().convertValue(args, SetGroupIconRequest.class);
          String prompt = request.prompt();
          if (StringUtils.isBlank(prompt)) {
            return "missing prompt";
          }
          Optional<byte[]> imageBytes = generateImageBytes(prompt);
          if (imageBytes.isEmpty()) {
            return "no image";
          }
          try (var icon = TemporaryAttachment.create("bb-group-icon-", ".png")) {
            Files.write(icon.path(), imageBytes.get());
            return bbHttpClientWrapper.setConversationIcon(chatGuid, icon.path())
                ? "updated"
                : "failed";
          } catch (Exception e) {
            return "failed";
          }
        });
  }

  private Optional<byte[]> generateImageBytes(String prompt) {
    try {
      ImageGenerateParams params =
          ImageGenerateParams.builder()
              .prompt(prompt)
              .model("gpt-image-2.6-sunburst")
              .size(ImageGenerateParams.Size._1024X1024)
              .outputFormat(ImageGenerateParams.OutputFormat.PNG)
              .build();
      ImagesResponse response = openAiSupplier.get().images().generate(params);
      List<Image> images = response.data().orElse(List.of());
      if (images.isEmpty()) return Optional.empty();
      Image image = images.getFirst();
      return image
          .b64Json()
          .map(Base64.getDecoder()::decode)
          .or(() -> image.url().flatMap(this::downloadImage));
    } catch (RuntimeException ignored) {
      return Optional.empty();
    }
  }

  private Optional<byte[]> downloadImage(String url) {
    if (url.isBlank()) {
      return Optional.empty();
    }
    try (InputStream input = URI.create(url).toURL().openStream()) {
      return Optional.of(input.readAllBytes());
    } catch (Exception ignored) {
      return Optional.empty();
    }
  }
}
