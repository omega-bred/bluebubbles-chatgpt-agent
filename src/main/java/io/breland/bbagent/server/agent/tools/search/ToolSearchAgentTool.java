package io.breland.bbagent.server.agent.tools.search;

import static io.breland.bbagent.server.agent.tools.JsonSchemaUtilities.functionParameters;
import static io.breland.bbagent.server.agent.tools.JsonSchemaUtilities.objectSchema;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.breland.bbagent.server.agent.IncomingMessage;
import io.breland.bbagent.server.agent.tools.AgentTool;
import io.breland.bbagent.server.agent.tools.ToolContext;
import io.breland.bbagent.server.agent.tools.ToolJson;
import io.breland.bbagent.server.agent.tools.ToolProvider;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.springframework.ai.tool.toolsearch.ToolReference;
import org.springframework.ai.tool.toolsearch.ToolSearchRequest;
import org.springframework.ai.tool.toolsearch.index.lucene.LuceneToolIndex;

@RequiredArgsConstructor
public final class ToolSearchAgentTool implements ToolProvider {
  public static final String TOOL_NAME = "toolSearchTool";
  private static final int DEFAULT_MAX_RESULTS = 5;
  private static final int MIN_MAX_RESULTS = 1;
  private static final int MAX_MAX_RESULTS = 10;
  private static final String CATEGORIES =
      "bluebubbles, google_calendar, website, assistant, scheduled, memory, kubernetes, feedback,"
          + " limits, wallart, gayodex, other";

  private final ObjectMapper objectMapper;
  private final BiFunction<IncomingMessage, String, List<ToolIndexEntry>> toolEntriesProvider;

  @Override
  public AgentTool getTool() {
    return new AgentTool(
        TOOL_NAME,
        """
        Search for tools in the tool registry to discover capabilities for completing the current task.
        Use this when you need functionality not provided by your currently available tools.
        The search checks tool names, descriptions, categories, and parameter information to find
        relevant tools. It returns tool names; those tools will be expanded into full definitions on
        the next model call so you can invoke them normally.
        """,
        functionParameters(
            objectSchema(
                Map.of(
                    "query",
                    Map.of(
                        "type",
                        "string",
                        "description",
                        "A natural language search query describing the tool capability you need."),
                    "maxResults",
                    Map.of(
                        "type",
                        "integer",
                        "minimum",
                        MIN_MAX_RESULTS,
                        "maximum",
                        MAX_MAX_RESULTS,
                        "description",
                        "Maximum number of tool references to return. Default is 5."),
                    "categoryFilter",
                    Map.of(
                        "type",
                        "string",
                        "description",
                        "Optional category filter. Known categories: " + CATEGORIES + ".")),
                List.of("query"))),
        false,
        this::search);
  }

  private String search(ToolContext context, JsonNode args) {
    if (args == null) return "[]";
    String query = args.path("query").asText("").trim();
    if (query.isBlank()) {
      return "[]";
    }
    int maxResults = maxResults(args.path("maxResults"));
    String categoryFilter = StringUtils.trimToNull(args.path("categoryFilter").asText(null));
    List<ToolIndexEntry> toolEntries =
        toolEntriesProvider.apply(context == null ? null : context.message(), categoryFilter);
    String sessionId = "agent-tool-search-" + UUID.randomUUID();
    try (LuceneToolIndex searcher = new LuceneToolIndex(0.2f)) {
      for (ToolIndexEntry entry : toolEntries) {
        searcher.indexTool(
            sessionId,
            ToolReference.builder().toolName(entry.toolName()).summary(entry.summary()).build());
      }
      List<String> toolNames =
          searcher
              .search(new ToolSearchRequest(sessionId, query, maxResults, categoryFilter))
              .toolReferences()
              .stream()
              .map(ToolReference::toolName)
              .distinct()
              .toList();
      return objectMapper.writeValueAsString(toolNames);
    } catch (IOException | RuntimeException e) {
      return "[]";
    }
  }

  private static int maxResults(JsonNode value) {
    int requested =
        value.canConvertToInt()
            ? value.asInt()
            : value.isTextual()
                ? NumberUtils.toInt(value.asText(), DEFAULT_MAX_RESULTS)
                : DEFAULT_MAX_RESULTS;
    return Math.clamp(requested, MIN_MAX_RESULTS, MAX_MAX_RESULTS);
  }

  private record ToolSummary(String name, String category, String description, String parameters) {}

  public static String summaryFor(AgentTool tool, String category, ObjectMapper objectMapper) {
    var summary =
        new ToolSummary(
            tool.name(),
            category,
            tool.description(),
            ToolJson.stringify(objectMapper, tool.parameters(), ""));
    return ToolJson.stringify(
        objectMapper,
        summary,
        tool.name() + " " + category + " " + StringUtils.defaultString(tool.description()));
  }

  public record ToolIndexEntry(String toolName, String summary) {}
}
