package io.github.vinitthummar.peppollab.adapters;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vinitthummar.peppollab.api.AdapterResult;
import io.github.vinitthummar.peppollab.core.EphemeralPki;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class SmpCapabilityTest {
  private static final String DOCUMENT =
      "urn:oasis:names:specification:ubl:schema:xsd:Invoice-2::Invoice##"
          + "urn:cen.eu:en16931:2017#compliant#urn:fdc:peppol.eu:2017:poacc:billing:3.0::2.1";
  private static final String BILLING = "urn:fdc:peppol.eu:2017:poacc:billing:01:1.0";
  private static EphemeralPki pki;
  private static String certificate;

  @BeforeAll
  static void createCertificate() throws Exception {
    pki = EphemeralPki.create();
    certificate = Base64.getEncoder().encodeToString(pki.receiverCertificate().getEncoded());
  }

  @AfterAll
  static void deleteKeys() throws Exception {
    pki.close();
  }

  @Test
  void selectsTheEndpointOfTheRequiredProcessAndTransport() {
    AdapterResult result = SmpCapability.check(metadata(DOCUMENT, List.of(
        process("urn:fdc:peppol.eu:2017:poacc:selfbilling:01:1.0", "http://127.0.0.1:1/other",
            "peppol-transport-as4-v2_0", "2099-12-31T23:59:59Z"),
        process(BILLING, "http://127.0.0.1:2/as4", "peppol-transport-as4-v2_0",
            "2099-12-31T23:59:59Z"))), required(BILLING));

    assertThat(result.outcome()).isEqualTo("SUCCESS");
    assertThat(result.outputs())
        .containsEntry("endpointUrl", "http://127.0.0.1:2/as4")
        .containsEntry("processIdentifier", BILLING)
        .containsEntry("documentIdentifier", DOCUMENT)
        .containsEntry("capability", "VERIFIED")
        .containsKeys("receiverCertificateBase64", "receiverCertificateSha256");
    assertThat(result.evidence()).extracting(e -> e.type()).contains("smp.capability");
  }

  @Test
  void missingProcessListsWhatTheReceiverDoesAdvertise() {
    AdapterResult result = SmpCapability.check(metadata(DOCUMENT, List.of(
        process("urn:fdc:peppol.eu:2017:poacc:selfbilling:01:1.0", "http://127.0.0.1:1/as4",
            "peppol-transport-as4-v2_0", "2099-12-31T23:59:59Z"))), required(BILLING));

    assertThat(result.outcome()).isEqualTo("CAPABILITY_MISSING");
    assertThat(result.body())
        .contains("required document busdox-docid-qns::" + DOCUMENT)
        .contains("cenbii-procid-ubl::urn:fdc:peppol.eu:2017:poacc:selfbilling:01:1.0");
    assertThat(result.outputs()).doesNotContainKeys("endpointUrl", "receiverCertificateBase64");
  }

  @Test
  void expiredEndpointsAndOtherTransportsAreNotUsable() {
    assertThat(SmpCapability.check(metadata(DOCUMENT, List.of(process(
        BILLING, "http://127.0.0.1:1/as4", "peppol-transport-as4-v2_0", "2020-01-01T00:00:00Z"))),
        required(BILLING)).body()).contains("expired at 2020-01-01T00:00:00Z");
    assertThat(SmpCapability.check(metadata(DOCUMENT, List.of(process(
        BILLING, "http://127.0.0.1:1/as4", "busdox-transport-as2-ver1p0", "2099-12-31T23:59:59Z"))),
        required(BILLING)).outcome()).isEqualTo("CAPABILITY_MISSING");
  }

  @Test
  void metadataForAnotherDocumentIsNotAcceptedAsCapability() {
    AdapterResult result = SmpCapability.check(metadata(DOCUMENT.replace("Invoice", "CreditNote"),
        List.of(process(BILLING, "http://127.0.0.1:1/as4", "peppol-transport-as4-v2_0",
            "2099-12-31T23:59:59Z"))), required(BILLING));
    assertThat(result.outcome()).isEqualTo("CAPABILITY_MISSING");
    assertThat(result.body()).contains("metadata describes document");
  }

  @Test
  void signedMetadataIsVerifiedAndItsSignerCanBePinned() throws Exception {
    String signed = sign(metadata(DOCUMENT, List.of(process(BILLING, "http://127.0.0.1:2/as4",
        "peppol-transport-as4-v2_0", "2099-12-31T23:59:59Z"))).body());
    String signer = PeppolBusinessEnvelope.sha256(pki.receiverCertificate().getEncoded());

    Map<String, Object> pinned = new java.util.HashMap<>(required(BILLING));
    pinned.put("requireSmpSignature", "true");
    pinned.put("smpSignerCertificateSha256", signer);
    AdapterResult verified = SmpCapability.check(body(signed), pinned);
    assertThat(verified.outcome()).isEqualTo("SUCCESS");
    assertThat(verified.outputs())
        .containsEntry("smpSignature", "VALID")
        .containsEntry("smpSignerCertificateSha256", signer);

    pinned.put("smpSignerCertificateSha256", "00".repeat(32));
    assertThat(SmpCapability.check(body(signed), pinned).outcome())
        .isEqualTo("SMP_SIGNATURE_UNTRUSTED");

    String tampered = signed.replace("http://127.0.0.1:2/as4", "http://127.0.0.1:3/as4");
    AdapterResult rejected = SmpCapability.check(body(tampered), required(BILLING));
    assertThat(rejected.outcome()).isEqualTo("SMP_SIGNATURE_INVALID");
    assertThat(rejected.outputs()).doesNotContainKey("endpointUrl");
  }

  @Test
  void unsignedMetadataIsReportedAndRejectedOnlyWhenASignatureIsRequired() {
    AdapterResult unsigned = metadata(DOCUMENT, List.of(process(BILLING, "http://127.0.0.1:2/as4",
        "peppol-transport-as4-v2_0", "2099-12-31T23:59:59Z")));
    assertThat(SmpCapability.check(unsigned, required(BILLING)).outputs())
        .containsEntry("smpSignature", "ABSENT");
    Map<String, Object> strict = new java.util.HashMap<>(required(BILLING));
    strict.put("requireSmpSignature", "true");
    assertThat(SmpCapability.check(unsigned, strict).outcome()).isEqualTo("SMP_SIGNATURE_MISSING");
  }

  private static AdapterResult body(String xml) {
    return new AdapterResult("SUCCESS", 200, xml, Map.of(), Duration.ZERO, List.of());
  }

  /** Signs like an SMP: enveloped RSA-SHA256 over the whole document, certificate in KeyInfo. */
  private static String sign(String xml) throws Exception {
    javax.xml.parsers.DocumentBuilderFactory factory =
        javax.xml.parsers.DocumentBuilderFactory.newInstance();
    factory.setNamespaceAware(true);
    org.w3c.dom.Document document = factory.newDocumentBuilder()
        .parse(new java.io.ByteArrayInputStream(xml.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    java.security.KeyStore store = java.security.KeyStore.getInstance("PKCS12");
    try (var in = java.nio.file.Files.newInputStream(pki.receiverKeyStorePath())) {
      store.load(in, pki.password());
    }
    java.security.PrivateKey key = (java.security.PrivateKey) store.getKey("receiver", pki.password());
    javax.xml.crypto.dsig.XMLSignatureFactory signatures =
        javax.xml.crypto.dsig.XMLSignatureFactory.getInstance("DOM");
    var reference = signatures.newReference("",
        signatures.newDigestMethod(javax.xml.crypto.dsig.DigestMethod.SHA256, null),
        List.of(signatures.newTransform(javax.xml.crypto.dsig.Transform.ENVELOPED,
            (javax.xml.crypto.dsig.spec.TransformParameterSpec) null)), null, null);
    var signedInfo = signatures.newSignedInfo(
        signatures.newCanonicalizationMethod(javax.xml.crypto.dsig.CanonicalizationMethod.INCLUSIVE,
            (javax.xml.crypto.dsig.spec.C14NMethodParameterSpec) null),
        signatures.newSignatureMethod("http://www.w3.org/2001/04/xmldsig-more#rsa-sha256", null),
        List.of(reference));
    var keyInfoFactory = signatures.getKeyInfoFactory();
    var keyInfo = keyInfoFactory.newKeyInfo(List.of(
        keyInfoFactory.newX509Data(List.of(pki.receiverCertificate()))));
    signatures.newXMLSignature(signedInfo, keyInfo).sign(
        new javax.xml.crypto.dsig.dom.DOMSignContext(key, document.getDocumentElement()));
    var out = new java.io.StringWriter();
    javax.xml.transform.TransformerFactory.newInstance().newTransformer().transform(
        new javax.xml.transform.dom.DOMSource(document), new javax.xml.transform.stream.StreamResult(out));
    return out.toString();
  }

  private static Map<String, Object> required(String process) {
    return Map.of(
        "documentScheme", "busdox-docid-qns",
        "documentValue", DOCUMENT,
        "requireProcessScheme", "cenbii-procid-ubl",
        "requireProcessValue", process);
  }

  private static String process(String id, String address, String transport, String expires) {
    return """
        <Process>
          <id:ProcessIdentifier scheme="cenbii-procid-ubl">%s</id:ProcessIdentifier>
          <ServiceEndpointList><Endpoint transportProfile="%s">
            <EndpointReference xmlns="http://www.w3.org/2005/08/addressing"><Address>%s</Address></EndpointReference>
            <RequireBusinessLevelSignature>false</RequireBusinessLevelSignature>
            <ServiceActivationDate>2020-01-01T00:00:00Z</ServiceActivationDate>
            <ServiceExpirationDate>%s</ServiceExpirationDate>
            <Certificate>%s</Certificate>
            <ServiceDescription>test</ServiceDescription>
            <TechnicalContactUrl>mailto:test@example.invalid</TechnicalContactUrl>
          </Endpoint></ServiceEndpointList>
        </Process>
        """.formatted(id, transport, address, expires, certificate);
  }

  private static AdapterResult metadata(String document, List<String> processes) {
    String xml = """
        <SignedServiceMetadata xmlns="http://busdox.org/serviceMetadata/publishing/1.0/"
                               xmlns:id="http://busdox.org/transport/identifiers/1.0/">
          <ServiceMetadata><ServiceInformation>
            <id:ParticipantIdentifier scheme="iso6523-actorid-upis">0088:0000000000024</id:ParticipantIdentifier>
            <id:DocumentIdentifier scheme="busdox-docid-qns">%s</id:DocumentIdentifier>
            <ProcessList>%s</ProcessList>
          </ServiceInformation></ServiceMetadata>
        </SignedServiceMetadata>
        """.formatted(document, String.join("", processes));
    return new AdapterResult("SUCCESS", 200, xml, Map.of(), Duration.ZERO, List.of());
  }
}
