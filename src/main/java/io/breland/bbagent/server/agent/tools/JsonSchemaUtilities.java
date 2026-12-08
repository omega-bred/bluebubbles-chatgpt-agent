package io.breland.bbagent.server.agent.tools;

import com.openai.core.JsonValue;
import com.openai.models.responses.FunctionTool;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.core.converter.ResolvedSchema;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.core.util.ObjectMapperFactory;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.core.type.TypeReference;

public final class JsonSchemaUtilities {
  private JsonSchemaUtilities() {}

  static {
    // Tool request objects deserialize with Jackson 2; keep Swagger's schema defaults aligned.
    ObjectMapperFactory.setJackson2Compatibility(true);
  }

  public static final FunctionTool.Parameters NO_ARGUMENTS =
      functionParameters(
          Map.of("type", "object", "properties", Map.of(), "additionalProperties", false));

  public static FunctionTool.Parameters jsonSchema(Map<String, Object> schema) {
    Map<String, Object> normalized = new LinkedHashMap<>(schema);
    normalized.putIfAbsent("additionalProperties", false);
    if (!normalized.containsKey("required")) {
      Object propertiesObj = normalized.get("properties");
      if (propertiesObj instanceof Map<?, ?> propertiesMap) {
        normalized.put("required", propertiesMap.keySet().stream().map(String::valueOf).toList());
      }
    }
    return functionParameters(normalized);
  }

  public static FunctionTool.Parameters jsonSchema(Class<?> schemaClass) {
    ResolvedSchema resolved = ModelConverters.getInstance().readAllAsResolvedSchema(schemaClass);
    Map<String, Object> schema =
        Json.mapper().convertValue(resolved.schema, new TypeReference<Map<String, Object>>() {});
    Map<String, Object> normalized = new LinkedHashMap<>(schema);
    normalized.putIfAbsent("type", "object");
    normalized.putIfAbsent("properties", new LinkedHashMap<>());
    normalized.putIfAbsent("additionalProperties", false);
    return functionParameters(normalized);
  }

  public static Map<String, Object> objectSchema(Map<String, ?> properties, List<String> required) {
    return Map.of(
        "type",
        "object",
        "properties",
        properties,
        "required",
        required,
        "additionalProperties",
        false);
  }

  public static FunctionTool.Parameters functionParameters(Map<String, Object> schema) {
    FunctionTool.Parameters.Builder builder = FunctionTool.Parameters.builder();
    schema.forEach((key, value) -> builder.putAdditionalProperty(key, JsonValue.from(value)));
    return builder.build();
  }
}
