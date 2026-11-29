package io.breland.bbagent.server.agent.location;

import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public record ReverseLocationLookupResult(String displayName, Map<String, String> address) {
  public String approximateAddress() {
    if (displayName != null && !displayName.isBlank()) {
      return displayName;
    }
    if (address == null || address.isEmpty()) {
      return null;
    }

    String formatted =
        Stream.of(
                streetAddress(),
                firstPresent("neighbourhood", "suburb", "quarter"),
                firstPresent("city", "town", "village", "hamlet", "municipality", "county"),
                firstPresent("state"),
                firstPresent("postcode"),
                firstPresent("country"))
            .filter(part -> part != null && !part.isBlank())
            .distinct()
            .collect(Collectors.joining(", "));
    return formatted.isEmpty() ? null : formatted;
  }

  private String streetAddress() {
    String road = firstPresent("road", "pedestrian", "footway", "path");
    String houseNumber = firstPresent("house_number");
    if (road == null) {
      return houseNumber;
    }
    if (houseNumber == null) {
      return road;
    }
    return houseNumber + " " + road;
  }

  private String firstPresent(String... keys) {
    for (String key : keys) {
      String value = address.get(key);
      if (value != null && !value.isBlank()) {
        return value;
      }
    }
    return null;
  }
}
