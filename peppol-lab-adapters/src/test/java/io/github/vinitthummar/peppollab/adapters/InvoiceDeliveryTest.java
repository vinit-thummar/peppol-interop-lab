package io.github.vinitthummar.peppollab.adapters;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vinitthummar.peppollab.api.AdapterResult;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class InvoiceDeliveryTest {
  @Test
  void refusesToSendBytesThatDifferFromTheValidatedDocument() throws Exception {
    Map<String, Object> parameters = parameters(PeppolBusinessEnvelopeTest.bundledInvoice());
    parameters.put("expectedDocumentSha256", "00".repeat(32));

    InvoiceDelivery delivery = InvoiceDelivery.from(parameters);

    assertThat(delivery.digestMismatch()).isNotNull();
    assertThat(delivery.digestMismatch().outcome()).isEqualTo("CORRELATION_MISMATCH");
    assertThat(delivery.digestMismatch().body()).contains("Refusing to send");
  }

  @Test
  void correlationKeepsReceiptAndBusinessAcceptanceDistinct() throws Exception {
    byte[] invoice = PeppolBusinessEnvelopeTest.bundledInvoice();
    InvoiceDelivery delivery = InvoiceDelivery.from(parameters(invoice));
    Map<String, String> observed = new LinkedHashMap<>(
        PeppolBusinessEnvelope.read(delivery.envelope()).values());

    AdapterResult verified = delivery.correlate(receipt(), observed);
    assertThat(verified.outcome()).isEqualTo("SUCCESS");
    assertThat(verified.outputs())
        .containsEntry("receiverCorrelation", "VERIFIED")
        .containsEntry("businessAcceptance", "NOT_OBSERVED")
        .containsEntry("documentSha256", PeppolBusinessEnvelope.sha256(invoice));
    assertThat(verified.evidence()).extracting(e -> e.type())
        .contains("invoice.correlation", "business.acceptance");

    observed.put("businessDocumentC14nSha256", "ff".repeat(32));
    AdapterResult tampered = delivery.correlate(receipt(), observed);
    assertThat(tampered.outcome()).isEqualTo("CORRELATION_MISMATCH");
    assertThat(tampered.body()).contains("businessDocumentC14nSha256 sent");

    assertThat(delivery.correlate(receipt(), null).outputs())
        .containsEntry("receiverCorrelation", "NOT_AVAILABLE");
  }

  private static AdapterResult receipt() {
    return new AdapterResult("SUCCESS", 200, "SignalMessage Receipt", Map.of(), Duration.ZERO,
        List.of(), Map.of("messageId", "m@lab"));
  }

  private static Map<String, Object> parameters(byte[] invoice) {
    Map<String, Object> parameters = new HashMap<>();
    parameters.put("businessDocumentBase64", Base64.getEncoder().encodeToString(invoice));
    parameters.put("expectedDocumentSha256", PeppolBusinessEnvelope.sha256(invoice));
    parameters.put("senderParticipant", "iso6523-actorid-upis::0088:0000000000017");
    parameters.put("receiverParticipant", "iso6523-actorid-upis::0088:0000000000024");
    parameters.put("documentTypeIdentifier",
        "busdox-docid-qns::urn:oasis:names:specification:ubl:schema:xsd:Invoice-2::Invoice##"
            + "urn:cen.eu:en16931:2017#compliant#urn:fdc:peppol.eu:2017:poacc:billing:3.0::2.1");
    parameters.put("processIdentifier",
        "cenbii-procid-ubl::urn:fdc:peppol.eu:2017:poacc:billing:01:1.0");
    parameters.put("countryC1", "BE");
    return parameters;
  }
}
