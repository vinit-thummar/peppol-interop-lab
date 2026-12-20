package io.github.vinitthummar.peppollab.adapters;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vinitthummar.peppollab.api.AdapterContext;
import io.github.vinitthummar.peppollab.api.AdapterRequest;
import io.github.vinitthummar.peppollab.api.AdapterResult;
import io.github.vinitthummar.peppollab.api.TargetConfig;
import io.github.vinitthummar.peppollab.core.EphemeralPki;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class As4InboxAdapterTest {
  private static final String INVOICE_ID = "00000000-0000-4000-8000-0000000000a1";

  @TempDir Path output;

  @Test
  void receivesAnMlsOverAs4AndChecksWhatItAnswers() throws Exception {
    try (EphemeralPki pki = EphemeralPki.create()) {
      Map<String, String> fixtures = pki.runtimeValues();
      TargetConfig inbox = new TargetConfig("as4-inbox",
          URI.create("http://127.0.0.1:" + freePort()), Map.of(
              "keyStore", fixtures.get("fixture:pki-receiver"),
              "keyAlias", "receiver",
              "keyPassword", fixtures.get("fixture:pki-password"),
              "trustCertificate", fixtures.get("fixture:pki-ca")));
      AdapterContext context = new AdapterContext(output, false, fixtures);
      As4InboxAdapter adapter = new As4InboxAdapter();
      try {
        AdapterResult opened = adapter.execute(inbox,
            new AdapterRequest(As4InboxAdapter.OPEN_ACTION, Map.of(), Duration.ofSeconds(5)), context);
        assertThat(opened.outcome()).isEqualTo("SUCCESS");
        assertThat(opened.outputs())
            .containsEntry("endpointUrl", inbox.baseUrl() + "/as4")
            .containsEntry("transportProfile", "peppol-transport-as4-v2_0")
            .doesNotContainKey("mlsParticipantValue");
        assertThat(Base64.getDecoder().decode(opened.outputs().get("receiverCertificateBase64")))
            .isEqualTo(pki.receiverCertificate().getEncoded());
        // Opening again reuses the running inbox.
        assertThat(adapter.execute(inbox, new AdapterRequest(As4InboxAdapter.OPEN_ACTION, Map.of(),
            Duration.ofSeconds(5)), context).outputs()).isEqualTo(opened.outputs());

        Map<String, Object> send = new HashMap<>();
        send.put("endpointUrl", opened.outputs().get("endpointUrl"));
        send.put("receiverCertificateBase64", opened.outputs().get("receiverCertificateBase64"));
        send.put("businessDocumentBase64", Base64.getEncoder().encodeToString(
            PhossMlsObservationTest.bareMls("AB", INVOICE_ID)));
        send.put("senderParticipant", "iso6523-actorid-upis::0242:000001");
        send.put("receiverParticipant", "iso6523-actorid-upis::0242:000002");
        send.put("documentTypeIdentifier", As4InboxAdapter.MLS_DOCUMENT_TYPE);
        send.put("processIdentifier", As4InboxAdapter.MLS_PROCESS);
        send.put("countryC1", "BE");
        AdapterResult sent = new DirectAs4Adapter().execute(
            new TargetConfig("direct-as4", inbox.baseUrl(), Map.of()),
            new AdapterRequest("as4.send", send, Duration.ofSeconds(10)), context);
        assertThat(sent.outcome()).withFailMessage(sent.body()).isEqualTo("SUCCESS");

        AdapterResult verified = await(adapter, inbox, context, INVOICE_ID, "AB", Duration.ofSeconds(5));
        assertThat(verified.outcome()).withFailMessage(verified.body()).isEqualTo("SUCCESS");
        assertThat(verified.outputs())
            .containsEntry("mlsObservation", "VERIFIED")
            .containsEntry("mlsResponseCode", "AB")
            .containsEntry("mlsTransmissionStatus", "received")
            .containsKey("mlsSbdhInstanceIdentifier");
        assertThat(verified.evidence().get(0).attributes())
            .containsEntry("mlsSender", "0242:000001")
            .containsEntry("answers", INVOICE_ID);
        assertThat(verified.body()).doesNotContain("ApplicationResponse xmlns");

        AdapterResult wrongCode = await(adapter, inbox, context, INVOICE_ID, "AP", Duration.ofSeconds(5));
        assertThat(wrongCode.outcome()).isEqualTo("MLS_MISMATCH");
        assertThat(wrongCode.outputs()).containsEntry("mlsObservation", "MISMATCH");

        AdapterResult other = await(adapter, inbox, context,
            "00000000-0000-4000-8000-0000000000ff", null, Duration.ofMillis(600));
        assertThat(other.outcome()).isEqualTo("MLS_NOT_OBSERVED");
        assertThat(other.body()).contains("1 other message(s) arrived");
      } finally {
        adapter.cleanup(inbox, context);
      }
      // The inbox is gone after cleanup.
      assertThat(adapter.execute(inbox, new AdapterRequest(As4InboxAdapter.OPEN_ACTION, Map.of(),
          Duration.ofSeconds(5)), context).outcome()).isEqualTo("SUCCESS");
      adapter.close();
    }
  }

  @Test
  void derivesTheMlsParticipantFromAPeppolSeatCertificate() throws Exception {
    assertThat(As4InboxAdapter.seatNumber(certificate("CN=POP000123,O=Lab,C=BE"))).isEqualTo("000123");
    assertThat(As4InboxAdapter.seatNumber(certificate("CN=receiver.interop.invalid"))).isNull();
  }

  private static AdapterResult await(As4InboxAdapter adapter, TargetConfig inbox,
      AdapterContext context, String answers, String code, Duration timeout) throws Exception {
    Map<String, Object> parameters = new HashMap<>();
    parameters.put("sbdhInstanceIdentifier", answers);
    if (code != null) parameters.put("expectedResponseCode", code);
    return adapter.execute(inbox,
        new AdapterRequest(As4InboxAdapter.AWAIT_MLS_ACTION, parameters, timeout), context);
  }

  private static int freePort() throws Exception {
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      return socket.getLocalPort();
    }
  }

  private static X509Certificate certificate(String subject) throws Exception {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(2048);
    KeyPair keys = generator.generateKeyPair();
    X500Name name = new X500Name(subject);
    Instant now = Instant.now();
    var holder = new JcaX509v3CertificateBuilder(name, BigInteger.ONE, Date.from(now),
        Date.from(now.plusSeconds(3600)), name, keys.getPublic())
        .build(new JcaContentSignerBuilder("SHA256withRSA").build(keys.getPrivate()));
    return new JcaX509CertificateConverter().getCertificate(holder);
  }
}
