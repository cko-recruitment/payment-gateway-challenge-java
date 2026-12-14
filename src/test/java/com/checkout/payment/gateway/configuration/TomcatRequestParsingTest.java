package com.checkout.payment.gateway.configuration;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.OutputStream;
import java.io.Serial;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "server.address=127.0.0.1")
@Import(TomcatRequestParsingTest.ParserConfiguration.class)
class TomcatRequestParsingTest {

  @LocalServerPort
  private int port;

  @ParameterizedTest(name = "{0}")
  @MethodSource("trailers")
  void validatesTrailersEvenWhenTheApplicationHandlesTheReadFailure(String description,
      String trailer, int expectedStatus) throws IOException {
    String request = "POST /_test/request-body HTTP/1.1\r\n"
        + "Host: localhost\r\n"
        + "Transfer-Encoding: chunked\r\n"
        + "Content-Type: text/plain\r\n"
        + "Connection: close\r\n\r\n"
        + "5\r\nprobe\r\n0\r\n" + trailer + "\r\n\r\n";

    try (Socket socket = new Socket()) {
      socket.connect(new InetSocketAddress("127.0.0.1", port), 5000);
      socket.setSoTimeout(5000);
      socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
      socket.getOutputStream().flush();

      String response = new String(socket.getInputStream().readAllBytes(),
          StandardCharsets.US_ASCII);
      assertThat(response).startsWith("HTTP/1.1 " + expectedStatus + " ");
    }
  }

  static Stream<Arguments> trailers() {
    return Stream.of(
        Arguments.of("valid trailer is accepted", "X-Probe: ok", 200),
        Arguments.of("invalid trailer name is rejected", "X@Probe: invalid", 400),
        Arguments.of("oversized trailer is rejected", "X-Probe: " + "x".repeat(256), 400));
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class ParserConfiguration {

    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> trailerLimit() {
      return factory -> factory.addConnectorCustomizers(connector ->
          connector.setProperty("maxTrailerSize", "128"));
    }

    @Bean
    ServletRegistrationBean<BodyReaderServlet> bodyReader() {
      return new ServletRegistrationBean<>(new BodyReaderServlet(), "/_test/request-body");
    }
  }

  static class BodyReaderServlet extends HttpServlet {

    @Serial
    private static final long serialVersionUID = 1L;

    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response)
        throws IOException {
      try {
        request.getInputStream().transferTo(OutputStream.nullOutputStream());
      } catch (IOException exception) {
        // The container must retain HTTP 400 even when application code handles this failure.
        response.getWriter().write("body read failed");
        return;
      }
      response.getWriter().write("body accepted");
    }
  }
}