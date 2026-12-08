package io.breland.bbagent.server.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.breland.bbagent.server.agent.tools.giphy.GiphyClient;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
@DisabledOnOs(OS.LINUX)
@Tag("live")
class GiphyClientTest {

  @Autowired private GiphyClient giphyClient;

  @Test
  void searchReturnsAGifWithAUrl() {
    var hotdogs = giphyClient.searchGifs("hotdogs", 5, null, "en");
    assertThat(hotdogs).isNotEmpty();
    assertThat(hotdogs.getFirst().url()).isNotBlank();
  }
}
