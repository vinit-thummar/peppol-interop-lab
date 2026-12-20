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
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PhossMlsObservationTest {
  private static final String INVOICE_ID = "00000000-0000-4000-8000-0000000000a1";
  private static final String MLS_ID = "00000000-0000-4000-8000-0000000000b2";
  private static final PeppolBusinessEnvelope.Routing MLS_ROUTING = new PeppolBusinessEnvelope.Routing(
      "iso6523-actorid-upis::0242:000001",
      "iso6523-actorid-upis::0242:000002",
      "busdox-docid-qns::urn:oasis:names:specification:ubl:schema:xsd:ApplicationResponse-2"
          + "::ApplicationResponse##urn:peppol:edec:mls:1.0::2.1",
      "cenbii-procid-ubl::urn:peppol:edec:mls",
      "BE",
      MLS_ID);

  @TempDir Path work;

  @Test
  void verifiesTheMlsPhossApCreatedForTheLabMessage() throws Exception {
    Path copies = Files.createDirectories(work.resolve("mls-copy"));
    Files.write(copies.resolve("unrelated.xml"), mls("AB", "00000000-0000-4000-8000-0000000000ff"));
    Files.writeString(copies.resolve("broken.xml"), "<not-an-sbd/>");
    Files.write(copies.resolve(MLS_ID + ".xml"), mls("AB", INVOICE_ID));
    HttpServer api = api("AB", "tx-mls-1");
    try {
      AdapterResult result = observe(api, copies, "AB", Duration.ofSeconds(5));

      assertThat(result.outcome()).isEqualTo("SUCCESS");
      assertThat(result.outputs())
          .containsEntry("mlsObservation", "VERIFIED")
          .containsEntry("mlsResponseCode", "AB")
          .containsEntry("mlsSbdhInstanceIdentifier", MLS_ID)
          .containsEntry("mlsTransmissionStatus", "failed");
      assertThat(result.evidence()).extracting(e -> e.type()).containsExactly("phoss.mls");
      assertThat(result.evidence().get(0).attributes())
          .containsEntry("answers", INVOICE_ID)
          .containsEntry("mlsSender", "0242:000001")
          .containsEntry("mlsReceiver", "0242:000002");

      AdapterResult wrongCode = observe(api, copies, "AP", Duration.ofSeconds(5));
      assertThat(wrongCode.outcome()).isEqualTo("MLS_MISMATCH");
      assertThat(wrongCode.outputs()).containsEntry("mlsObservation", "MISMATCH");
      assertThat(wrongCode.body()).contains("expectedResponseCode expected AP");
    } finally {
      api.stop(0);
    }
  }

  @Test
  void flagsAnMlsWhoseCodeDisagreesWithPhossAp() throws Exception {
    Path copies = Files.createDirectories(work.resolve("mls-copy"));
    Files.write(copies.resolve(MLS_ID + ".xml"), mls("RE", INVOICE_ID));
    HttpServer api = api("AB", "tx-mls-1");
    try {
      AdapterResult result = observe(api, copies, null, Duration.ofSeconds(5));
      assertThat(result.outcome()).isEqualTo("MLS_MISMATCH");
      assertThat(result.body()).contains("responseCode expected AB but the MLS has RE");
    } finally {
      api.stop(0);
    }
  }

  @Test
  void explainsAnMlsThatWasNotRequested() throws Exception {
    HttpServer api = api("AB", null);
    try {
      AdapterResult result = observe(api, work.resolve("missing"), "AB", Duration.ofMillis(800));
      assertThat(result.outcome()).isEqualTo("MLS_NOT_OBSERVED");
      assertThat(result.outputs())
          .containsEntry("mlsObservation", "NOT_OBSERVED")
          .containsEntry("mlsResponseCode", "AB");
      assertThat(result.body()).contains("MLS_TYPE=ALWAYS_SEND");
    } finally {
      api.stop(0);
    }
  }

  @Test
  void readsOnlyIdentifiersAndTheResponseCode() throws Exception {
    PhossMlsObservation.Mls read = PhossMlsObservation.read(mls("AP", INVOICE_ID));
    assertThat(read.values())
        .containsEntry("rootElement", "ApplicationResponse")
        .containsEntry("customizationId", PhossMlsObservation.MLS_CUSTOMIZATION_ID)
        .containsEntry("profileId", PhossMlsObservation.MLS_PROFILE_ID)
        .containsEntry("responseCode", "AP")
        .containsEntry("documentReference", INVOICE_ID)
        .containsEntry("sbdhInstanceIdentifier", MLS_ID);
    assertThat(PhossMlsObservation.read(bareMls("AB", INVOICE_ID)).values())
        .containsEntry("responseCode", "AB")
        .containsEntry("documentReference", INVOICE_ID)
        .doesNotContainKey("sbdhInstanceIdentifier");
    assertThat(PhossMlsObservation.outboundUri(URI.create("http://ap:8080"), "tx 1").toString())
        .isEqualTo("http://ap:8080/api/outbound/status-by-id/tx+1");
  }

  private AdapterResult observe(HttpServer api, Path copies, String expectedCode, Duration timeout)
      throws Exception {
    Path token = Files.writeString(work.resolve("token"), "lab-token");
    TargetConfig target = new TargetConfig("phoss",
        URI.create("http://127.0.0.1:" + api.getAddress().getPort()),
        Map.of("apApi", "true", "authHeader", "X-Token", "authValue", "file:" + token,
            "mlsCopyDirectory", copies.toString()));
    Map<String, Object> parameters = new HashMap<>();
    parameters.put("sbdhInstanceIdentifier", INVOICE_ID);
    if (expectedCode != null) parameters.put("expectedResponseCode", expectedCode);
    return new PhossAdapter().execute(target,
        new AdapterRequest(PhossMlsObservation.ACTION, parameters, timeout),
        new AdapterContext(work, false, Map.of()));
  }

  static byte[] mls(String code, String answers) throws Exception {
    return PeppolBusinessEnvelope.wrap(bareMls(code, answers), MLS_ROUTING);
  }

  static byte[] bareMls(String code, String answers) {
    String xml = """
        <ApplicationResponse xmlns="urn:oasis:names:specification:ubl:schema:xsd:ApplicationResponse-2"
            xmlns:cac="urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2"
            xmlns:cbc="urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2">
          <cbc:CustomizationID>urn:peppol:edec:mls:1.0</cbc:CustomizationID>
          <cbc:ProfileID>urn:peppol:edec:mls</cbc:ProfileID>
          <cbc:ID>mls-1</cbc:ID>
          <cbc:IssueDate>2026-12-20</cbc:IssueDate>
          <cbc:IssueTime>10:00:00Z</cbc:IssueTime>
          <cac:SenderParty><cbc:EndpointID schemeID="0242">000001</cbc:EndpointID></cac:SenderParty>
          <cac:ReceiverParty><cbc:EndpointID schemeID="0242">000002</cbc:EndpointID></cac:ReceiverParty>
          <cac:DocumentResponse>
            <cac:Response><cbc:ResponseCode>%s</cbc:ResponseCode></cac:Response>
            <cac:DocumentReference><cbc:ID>%s</cbc:ID></cac:DocumentReference>
          </cac:DocumentResponse>
        </ApplicationResponse>
        """.formatted(code, answers);
    return xml.getBytes(StandardCharsets.UTF_8);
  }

  private static HttpServer api(String code, String mlsTransaction) throws Exception {
    HttpServer server = HttpServer.create(
        new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext("/api/inbound/status/", exchange -> {
      boolean known = exchange.getRequestURI().getPath().endsWith("/" + INVOICE_ID)
          && "lab-token".equals(exchange.getRequestHeaders().getFirst("X-Token"));
      String json = "{\"sbdhInstanceID\":\"" + INVOICE_ID + "\",\"status\":\"forwarded\","
          + "\"mlsResponseCode\":\"" + code + "\""
          + (mlsTransaction == null ? "" : ",\"mlsOutboundTransactionID\":\"" + mlsTransaction + "\"")
          + "}";
      byte[] body = json.getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(known ? 200 : 404, known ? body.length : -1);
      if (known) exchange.getResponseBody().write(body);
      exchange.close();
    });
    server.createContext("/api/outbound/status-by-id/", exchange -> {
      byte[] body = "{\"id\":\"tx-mls-1\",\"status\":\"failed\"}".getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(200, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    server.start();
    return server;
  }
}
