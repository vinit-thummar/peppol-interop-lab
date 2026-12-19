package io.github.vinitthummar.peppollab.adapters;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import io.github.vinitthummar.peppollab.api.AdapterContext;
import io.github.vinitthummar.peppollab.api.AdapterRequest;
import io.github.vinitthummar.peppollab.api.AdapterResult;
import io.github.vinitthummar.peppollab.api.TargetConfig;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PhossInboundObservationTest {
  private static final String ID = "00000000-0000-4000-8000-0000000000a1";
  private static final PeppolBusinessEnvelope.Routing ROUTING = new PeppolBusinessEnvelope.Routing(
      "iso6523-actorid-upis::0088:0000000000017",
      "iso6523-actorid-upis::0088:0000000000024",
      "busdox-docid-qns::urn:oasis:names:specification:ubl:schema:xsd:Invoice-2::Invoice##"
          + "urn:cen.eu:en16931:2017#compliant#urn:fdc:peppol.eu:2017:poacc:billing:3.0::2.1",
      "cenbii-procid-ubl::urn:fdc:peppol.eu:2017:poacc:billing:01:1.0",
      "BE",
      ID);

  @TempDir Path inbound;

  @Test
  void verifiesWhatPhossApReceivedAgainstWhatWasSent() throws Exception {
    byte[] invoice = PeppolBusinessEnvelopeTest.bundledInvoice();
    Files.write(inbound.resolve(ID + ".xml"), PeppolBusinessEnvelope.wrap(invoice, ROUTING));
    List<String> tokens = new CopyOnWriteArrayList<>();
    HttpServer api = statusApi(tokens);
    try {
      AdapterResult result = observe(api, expected(PeppolBusinessEnvelope.canonicalSha256(invoice)));

      assertThat(result.outcome()).isEqualTo("SUCCESS");
      assertThat(result.outputs())
          .containsEntry("receiverCorrelation", "VERIFIED")
          .containsEntry("phossInboundStatus", "forwarded")
          .containsEntry("businessAcceptance", "NOT_OBSERVED");
      assertThat(result.evidence()).extracting(e -> e.type())
          .containsExactly("phoss.inbound", "invoice.correlation");
      assertThat(tokens).isNotEmpty().allMatch("lab-token"::equals);
      assertThat(result.body()).doesNotContain("Invoice", "LAB-BIS");

      AdapterResult tampered = observe(api, expected("ff".repeat(32)));
      assertThat(tampered.outcome()).isEqualTo("CORRELATION_MISMATCH");
      assertThat(tampered.outputs()).containsEntry("receiverCorrelation", "MISMATCH");
    } finally {
      api.stop(0);
    }
  }

  @Test
  void reportsWhenNothingWasReceived() throws Exception {
    HttpServer api = statusApi(new CopyOnWriteArrayList<>());
    try {
      Map<String, Object> parameters = expected("00".repeat(32));
      parameters.put("sbdhInstanceIdentifier", "00000000-0000-4000-8000-0000000000ff");
      AdapterResult result = observe(api, parameters, Duration.ofMillis(800));
      assertThat(result.outcome()).isEqualTo("INBOUND_NOT_OBSERVED");
      assertThat(result.outputs()).containsEntry("receiverCorrelation", "NOT_AVAILABLE");
    } finally {
      api.stop(0);
    }
  }

  private AdapterResult observe(HttpServer api, Map<String, Object> parameters) throws Exception {
    return observe(api, parameters, Duration.ofSeconds(5));
  }

  private AdapterResult observe(HttpServer api, Map<String, Object> parameters, Duration timeout)
      throws Exception {
    Path token = Files.writeString(inbound.resolve("token"), "lab-token");
    TargetConfig target = new TargetConfig("phoss",
        URI.create("http://127.0.0.1:" + api.getAddress().getPort()),
        Map.of("apApi", "true", "authHeader", "X-Token", "authValue", "file:" + token,
            "inboundDirectory", inbound.toString()));
    return new PhossAdapter().execute(target,
        new AdapterRequest(PhossInboundObservation.ACTION, parameters, timeout),
        new AdapterContext(inbound, false, Map.of()));
  }

  private static Map<String, Object> expected(String c14n) {
    Map<String, Object> parameters = new HashMap<>();
    parameters.put("sbdhInstanceIdentifier", ID);
    parameters.put("expectedSender", ROUTING.sender());
    // Participant identifiers compare case-insensitively, as in the Peppol policy.
    parameters.put("expectedReceiver", ROUTING.receiver().toUpperCase(java.util.Locale.ROOT));
    parameters.put("expectedDocumentType", ROUTING.documentType());
    parameters.put("expectedProcess", ROUTING.process());
    parameters.put("expectedBusinessDocumentC14nSha256", c14n);
    return parameters;
  }

  private static HttpServer statusApi(List<String> tokens) throws Exception {
    HttpServer server = HttpServer.create(
        new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext("/api/inbound/status/", exchange -> {
      tokens.add(exchange.getRequestHeaders().getFirst("X-Token"));
      boolean known = exchange.getRequestURI().getPath().endsWith("/" + ID);
      byte[] body = known
          ? ("{\"id\":\"tx-1\",\"sbdhInstanceID\":\"" + ID + "\",\"status\":\"forwarded\"}")
              .getBytes(StandardCharsets.UTF_8)
          : new byte[0];
      exchange.sendResponseHeaders(known ? 200 : 404, known ? body.length : -1);
      if (known) exchange.getResponseBody().write(body);
      exchange.close();
    });
    server.start();
    return server;
  }
}
