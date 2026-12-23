package io.breland.bbagent.server.dev;

import jakarta.annotation.PreDestroy;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.apache.hc.client5.http.classic.methods.HttpDelete;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.classic.methods.HttpPatch;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.classic.methods.HttpPut;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.core5.http.ClassicHttpRequest;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntityContainer;
import org.apache.hc.core5.http.io.entity.InputStreamEntity;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExecutionChain;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.resource.ResourceHttpRequestHandler;
import org.springframework.web.util.ServletRequestPathUtils;

/**
 * Filter used during development to forward unknown requests to the front-end dev server running on
 * port 5174 if it is available.
 */
@Component
@Profile("!prod")
@Order(Ordered.HIGHEST_PRECEDENCE)
public class DevServerForwardFilter extends OncePerRequestFilter {

  public static final int DEV_SERVER_PORT = 5174;
  public static final String DEV_SERVER_HOST = "localhost";
  public static final String DEV_SERVER_URL =
      "http://%s:%d".formatted(DEV_SERVER_HOST, DEV_SERVER_PORT);
  private static final Set<String> PROXY_MANAGED_REQUEST_HEADERS =
      Set.of(
          "connection",
          "content-length",
          "host",
          "keep-alive",
          "proxy-authenticate",
          "proxy-authorization",
          "te",
          "trailer",
          "transfer-encoding",
          "upgrade");
  private final CloseableHttpClient httpClient = HttpClients.createDefault();
  private final ObjectProvider<HandlerMapping> handlerMappings;

  public DevServerForwardFilter(ObjectProvider<HandlerMapping> handlerMappings) {
    this.handlerMappings = handlerMappings;
  }

  @PreDestroy
  public void cleanup() {
    try {
      httpClient.close();
    } catch (Exception ignored) {
    }
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {

    boolean isWebsocket = "websocket".equalsIgnoreCase(request.getHeader("Upgrade"));

    if (!hasHandler(request) && isDevServerRunning() && !isWebsocket) {
      proxyHttp(request, response);
      return;
    }

    filterChain.doFilter(request, response);
  }

  private void proxyHttp(HttpServletRequest request, HttpServletResponse response)
      throws IOException {
    String uri =
        DEV_SERVER_URL
            + request.getRequestURI()
            + (request.getQueryString() != null ? "?" + request.getQueryString() : "");

    ClassicHttpRequest proxyReq =
        switch (request.getMethod()) {
          case "POST" -> new HttpPost(uri);
          case "PUT" -> new HttpPut(uri);
          case "PATCH" -> new HttpPatch(uri);
          case "DELETE" -> new HttpDelete(uri);
          default -> new HttpGet(uri);
        };

    Collections.list(request.getHeaderNames()).stream()
        .filter(DevServerForwardFilter::shouldForwardRequestHeader)
        .forEach(
            name ->
                Collections.list(request.getHeaders(name))
                    .forEach(value -> proxyReq.addHeader(name, value)));

    if (proxyReq instanceof HttpEntityContainer entityContainer && hasRequestBody(request)) {
      entityContainer.setEntity(
          new InputStreamEntity(
              request.getInputStream(),
              request.getContentLengthLong(),
              requestContentType(request)));
    }

    try (CloseableHttpResponse proxied = httpClient.execute(proxyReq)) {
      response.setStatus(proxied.getCode());
      for (Header h : proxied.getHeaders()) {
        response.setHeader(h.getName(), h.getValue());
      }
      if (proxied.getEntity() != null) {
        proxied.getEntity().writeTo(response.getOutputStream());
      }
    }
  }

  boolean hasHandler(HttpServletRequest request) throws ServletException {
    if (request.getRequestURI().equals("/")) {
      return false;
    }
    try {
      // Handler lookup sets MVC attributes. Keep those and the parsed path off the real request
      // until DispatcherServlet handles it, just as the former introspector did.
      HttpServletRequest lookupRequest = new HandlerLookupRequest(request);
      ServletRequestPathUtils.parseAndCache(lookupRequest);
      for (HandlerMapping mapping : handlerMappings.orderedStream().toList()) {
        HandlerExecutionChain handler = mapping.getHandler(lookupRequest);
        if (handler != null) {
          return !(handler.getHandler() instanceof ResourceHttpRequestHandler);
        }
      }
      return false;
    } catch (IllegalStateException ex) {
      return false;
    } catch (Exception ex) {
      throw new ServletException(ex);
    }
  }

  private static class HandlerLookupRequest extends HttpServletRequestWrapper {
    private final Map<String, Object> attributes = new HashMap<>();

    HandlerLookupRequest(HttpServletRequest request) {
      super(request);
      Collections.list(request.getAttributeNames())
          .forEach(name -> attributes.put(name, request.getAttribute(name)));
    }

    @Override
    public Object getAttribute(String name) {
      return attributes.get(name);
    }

    @Override
    public Enumeration<String> getAttributeNames() {
      return Collections.enumeration(attributes.keySet());
    }

    @Override
    public void setAttribute(String name, Object value) {
      if (value == null) {
        removeAttribute(name);
      } else {
        attributes.put(name, value);
      }
    }

    @Override
    public void removeAttribute(String name) {
      attributes.remove(name);
    }
  }

  static boolean hasRequestBody(HttpServletRequest request) {
    return request.getContentLengthLong() > 0 || request.getHeader("Transfer-Encoding") != null;
  }

  static ContentType requestContentType(HttpServletRequest request) {
    String contentType = request.getContentType();
    if (contentType == null || contentType.isBlank()) {
      return ContentType.APPLICATION_OCTET_STREAM;
    }
    try {
      return ContentType.parse(contentType);
    } catch (RuntimeException e) {
      return ContentType.APPLICATION_OCTET_STREAM;
    }
  }

  static boolean shouldForwardRequestHeader(String name) {
    return name != null && !PROXY_MANAGED_REQUEST_HEADERS.contains(name.toLowerCase(Locale.ROOT));
  }

  private boolean isDevServerRunning() {
    try (Socket socket = new Socket()) {
      socket.connect(new InetSocketAddress(DEV_SERVER_HOST, DEV_SERVER_PORT), 100);
      return true;
    } catch (IOException ex) {
      return false;
    }
  }
}
