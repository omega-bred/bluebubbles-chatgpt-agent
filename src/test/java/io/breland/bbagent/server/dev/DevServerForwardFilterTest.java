package io.breland.bbagent.server.dev;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.apache.hc.core5.http.ContentType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.handler.SimpleUrlHandlerMapping;
import org.springframework.web.servlet.resource.ResourceHttpRequestHandler;
import org.springframework.web.util.ServletRequestPathUtils;

class DevServerForwardFilterTest {
  private DevServerForwardFilter filter;

  @AfterEach
  void closeFilter() {
    if (filter != null) {
      filter.cleanup();
    }
  }

  @Test
  void keepsControllerRoutesOnBackendWithoutLeakingLookupAttributes() throws Exception {
    configureFilter(
        mapping(10, Map.of("/**", new ResourceHttpRequestHandler())),
        mapping(0, Map.of("/api/v1/test", new Object())));
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/test");
    request.setAttribute("existing", "preserved");
    request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "original");

    assertThat(filter.hasHandler(request)).isTrue();
    assertThat(request.getAttribute("existing")).isEqualTo("preserved");
    assertThat(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE))
        .isEqualTo("original");
    assertThat(ServletRequestPathUtils.hasParsedRequestPath(request)).isFalse();
  }

  @Test
  void forwardsStaticResourceFallbackAndUnknownFrontendRoutes() throws Exception {
    configureFilter(
        mapping(0, Map.of("/api/v1/test", new Object())),
        mapping(10, Map.of("/assets/**", new ResourceHttpRequestHandler())));

    assertThat(filter.hasHandler(new MockHttpServletRequest("GET", "/assets/app.js"))).isFalse();
    assertThat(filter.hasHandler(new MockHttpServletRequest("GET", "/help"))).isFalse();
  }

  @Test
  void honorsFirstMatchingMappingAndExistingParsedPath() throws Exception {
    configureFilter(
        mapping(10, Map.of("/help", new Object())),
        mapping(0, Map.of("/**", new ResourceHttpRequestHandler())));
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/help");
    var originalPath = ServletRequestPathUtils.parseAndCache(request);

    assertThat(filter.hasHandler(request)).isFalse();
    assertThat(ServletRequestPathUtils.getParsedRequestPath(request)).isSameAs(originalPath);
  }

  @Test
  void forwardsHomePageEvenWhenRootControllerIsMapped() throws Exception {
    configureFilter(mapping(0, Map.of("/", new Object())));

    assertThat(filter.hasHandler(new MockHttpServletRequest("GET", "/"))).isFalse();
  }

  private void configureFilter(HandlerMapping... mappings) {
    var beans = new DefaultListableBeanFactory();
    for (int i = 0; i < mappings.length; i++) {
      beans.registerSingleton("mapping" + i, mappings[i]);
    }
    filter = new DevServerForwardFilter(beans.getBeanProvider(HandlerMapping.class));
  }

  private SimpleUrlHandlerMapping mapping(int order, Map<String, ?> handlers) {
    var mapping = new SimpleUrlHandlerMapping(handlers, order);
    mapping.setApplicationContext(new StaticApplicationContext());
    return mapping;
  }

  @Test
  void skipsEntityForRequestsWithoutBody() {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/help");

    assertThat(DevServerForwardFilter.hasRequestBody(request)).isFalse();
  }

  @Test
  void detectsChunkedRequestBodyWithoutContentLength() {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/help");
    request.addHeader("Transfer-Encoding", "chunked");

    assertThat(DevServerForwardFilter.hasRequestBody(request)).isTrue();
  }

  @Test
  void defaultsMissingContentTypeToBinary() {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/help");

    assertThat(DevServerForwardFilter.requestContentType(request))
        .isEqualTo(ContentType.APPLICATION_OCTET_STREAM);
  }

  @Test
  void parsesRequestContentTypeWithCharset() {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/help");
    request.setContentType("application/json; charset=UTF-8");

    assertThat(DevServerForwardFilter.requestContentType(request).getMimeType())
        .isEqualTo("application/json");
  }

  @Test
  void skipsHeadersManagedByProxyClient() {
    assertThat(DevServerForwardFilter.shouldForwardRequestHeader("Content-Length")).isFalse();
    assertThat(DevServerForwardFilter.shouldForwardRequestHeader("Transfer-Encoding")).isFalse();
    assertThat(DevServerForwardFilter.shouldForwardRequestHeader("Host")).isFalse();
    assertThat(DevServerForwardFilter.shouldForwardRequestHeader("Accept")).isTrue();
    assertThat(DevServerForwardFilter.shouldForwardRequestHeader("X-Requested-With")).isTrue();
  }
}
