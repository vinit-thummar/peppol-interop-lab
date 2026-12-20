package io.github.vinitthummar.peppollab.adapters;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class PeppolBusinessEnvelopeTest {
  private static final PeppolBusinessEnvelope.Routing ROUTING = new PeppolBusinessEnvelope.Routing(
      "iso6523-actorid-upis::0088:0000000000017",
      "iso6523-actorid-upis::0088:0000000000024",
      "busdox-docid-qns::urn:oasis:names:specification:ubl:schema:xsd:Invoice-2::Invoice##"
          + "urn:cen.eu:en16931:2017#compliant#urn:fdc:peppol.eu:2017:poacc:billing:3.0::2.1",
      "cenbii-procid-ubl::urn:fdc:peppol.eu:2017:poacc:billing:01:1.0",
      "BE",
      "00000000-0000-4000-8000-0000000000a1");

  @Test
  void envelopeRoundTripPreservesIdentifiersAndCanonicalDocument() throws Exception {
    byte[] invoice = bundledInvoice();

    byte[] envelope = PeppolBusinessEnvelope.wrap(invoice, ROUTING);
    PeppolBusinessEnvelope.Observation observed = PeppolBusinessEnvelope.read(envelope);

    assertThat(PeppolBusinessEnvelope.isEnvelope(envelope)).isTrue();
    assertThat(PeppolBusinessEnvelope.isEnvelope(invoice)).isFalse();
    assertThat(observed.values())
        .containsEntry("sbdhInstanceIdentifier", ROUTING.instanceIdentifier())
        .containsEntry("sbdhSender", ROUTING.sender())
        .containsEntry("sbdhReceiver", ROUTING.receiver())
        .containsEntry("sbdhDocumentType", ROUTING.documentType())
        .containsEntry("sbdhProcess", ROUTING.process())
        .containsEntry("sbdhCountryC1", "BE")
        .containsEntry("sbdhStandard", "urn:oasis:names:specification:ubl:schema:xsd:Invoice-2")
        .containsEntry("sbdhType", "Invoice")
        .containsEntry("sbdhTypeVersion", "2.1")
        .containsEntry("businessDocumentC14nSha256", PeppolBusinessEnvelope.canonicalSha256(invoice));
    assertThat(new String(envelope, StandardCharsets.UTF_8))
        .contains("COUNTRY_C1", "DOCUMENTID", "PROCESSID");
  }

  @Test
  void mlsTypeIsCarriedOnlyWhenRequested() throws Exception {
    PeppolBusinessEnvelope.Routing always = new PeppolBusinessEnvelope.Routing(
        ROUTING.sender(), ROUTING.receiver(), ROUTING.documentType(), ROUTING.process(),
        "BE", ROUTING.instanceIdentifier(), "ALWAYS_SEND");

    assertThat(PeppolBusinessEnvelope.read(PeppolBusinessEnvelope.wrap(bundledInvoice(), always))
        .values()).containsEntry("sbdhMlsType", "ALWAYS_SEND");
    assertThat(PeppolBusinessEnvelope.read(PeppolBusinessEnvelope.wrap(bundledInvoice(), ROUTING))
        .values()).doesNotContainKey("sbdhMlsType");

    PeppolBusinessEnvelope.Routing unknown = new PeppolBusinessEnvelope.Routing(
        ROUTING.sender(), ROUTING.receiver(), ROUTING.documentType(), ROUTING.process(),
        "BE", ROUTING.instanceIdentifier(), "SOMETIMES");
    assertThatThrownBy(() -> PeppolBusinessEnvelope.wrap(bundledInvoice(), unknown))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("mlsType");
  }

  @Test
  void canonicalDigestDetectsAChangedDocument() throws Exception {
    byte[] invoice = bundledInvoice();
    byte[] changed = new String(invoice, StandardCharsets.UTF_8)
        .replace("LAB-BIS-0001", "LAB-BIS-9999").getBytes(StandardCharsets.UTF_8);

    byte[] reindented = new String(invoice, StandardCharsets.UTF_8)
        .replace("\n  ", "\n\t").getBytes(StandardCharsets.UTF_8);
    byte[] paddedValue = new String(invoice, StandardCharsets.UTF_8)
        .replace(">LAB-BIS-0001<", "> LAB-BIS-0001<").getBytes(StandardCharsets.UTF_8);

    assertThat(PeppolBusinessEnvelope.canonicalSha256(changed))
        .isNotEqualTo(PeppolBusinessEnvelope.canonicalSha256(invoice));
    assertThat(PeppolBusinessEnvelope.canonicalSha256(paddedValue))
        .isNotEqualTo(PeppolBusinessEnvelope.canonicalSha256(invoice));
    assertThat(PeppolBusinessEnvelope.canonicalSha256(reindented))
        .isEqualTo(PeppolBusinessEnvelope.canonicalSha256(invoice));
  }

  @Test
  void incompleteRoutingIsRejectedBeforeSending() {
    PeppolBusinessEnvelope.Routing missingProcess = new PeppolBusinessEnvelope.Routing(
        ROUTING.sender(), ROUTING.receiver(), ROUTING.documentType(), "no-scheme",
        "BE", ROUTING.instanceIdentifier());
    assertThatThrownBy(() -> PeppolBusinessEnvelope.wrap(bundledInvoice(), missingProcess))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("process");
  }

  static byte[] bundledInvoice() throws IOException {
    try (InputStream in = PeppolBusinessEnvelopeTest.class.getResourceAsStream(
        "/peppol-lab/documents/v0.1/bis-billing-invoice-valid.xml")) {
      if (in == null) throw new IOException("bundled invoice missing from test classpath");
      return in.readAllBytes();
    }
  }
}
