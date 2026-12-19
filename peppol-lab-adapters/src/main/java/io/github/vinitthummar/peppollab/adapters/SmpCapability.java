package io.github.vinitthummar.peppollab.adapters;

import io.github.vinitthummar.peppollab.api.AdapterResult;
import io.github.vinitthummar.peppollab.api.Evidence;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * Decides whether Peppol SMP 1.x service metadata can receive one specific business document.
 *
 * <p>The metadata must describe the requested document type, list the required process, and offer
 * an endpoint with the required transport profile whose activation window contains "now". Only
 * then are the endpoint address and receiver certificate exported for delivery. Identifier schemes
 * compare case-insensitively and values exactly, following the Peppol identifier policy for
 * document types and processes.
 */
final class SmpCapability {
  static final String DEFAULT_TRANSPORT_PROFILE = "peppol-transport-as4-v2_0";
  private static final String SMP = "http://busdox.org/serviceMetadata/publishing/1.0/";
  private static final String IDS = "http://busdox.org/transport/identifiers/1.0/";
  private static final String WSA = "http://www.w3.org/2005/08/addressing";

  private SmpCapability() {}

  static boolean requested(Map<String, Object> parameters) {
    return parameters.containsKey("requireProcessValue");
  }

  static AdapterResult check(AdapterResult metadata, Map<String, Object> parameters) {
    String documentScheme = AdapterSupport.parameter(parameters, "documentScheme", "");
    String documentValue = AdapterSupport.parameter(parameters, "documentValue", "");
    String processScheme = AdapterSupport.parameter(parameters, "requireProcessScheme", "cenbii-procid-ubl");
    String processValue = AdapterSupport.parameter(parameters, "requireProcessValue", "");
    String transport = AdapterSupport.parameter(
        parameters, "requireTransportProfile", DEFAULT_TRANSPORT_PROFILE);
    Instant now = Instant.now();

    Document document;
    try {
      document = parse(metadata.body());
    } catch (Exception ex) {
      return missing(metadata, "service metadata could not be re-read: " + ex.getClass().getSimpleName(),
          documentScheme, documentValue, processScheme, processValue, transport, List.of());
    }
    SmpSignature.Result signature = SmpSignature.verify(document);
    AdapterResult rejected = signatureRejection(metadata, signature, parameters);
    if (rejected != null) return rejected;
    Element information = first(document.getDocumentElement(), SMP, "ServiceInformation");
    if (information == null) {
      return missing(metadata, "metadata has no ServiceInformation (redirects are not followed)",
          documentScheme, documentValue, processScheme, processValue, transport, List.of());
    }
    Element participant = first(information, IDS, "ParticipantIdentifier");
    Element advertisedDocument = first(information, IDS, "DocumentIdentifier");
    if (advertisedDocument == null
        || !advertisedDocument.getAttribute("scheme").equalsIgnoreCase(documentScheme)
        || !text(advertisedDocument).equals(documentValue)) {
      return missing(metadata, "metadata describes document "
              + (advertisedDocument == null ? "none"
                  : advertisedDocument.getAttribute("scheme") + "::" + text(advertisedDocument)),
          documentScheme, documentValue, processScheme, processValue, transport, List.of());
    }

    List<String> advertised = new ArrayList<>();
    for (Element process : all(information, SMP, "Process")) {
      Element id = first(process, IDS, "ProcessIdentifier");
      String scheme = id == null ? "" : id.getAttribute("scheme");
      String value = id == null ? "" : text(id);
      List<Element> endpoints = all(process, SMP, "Endpoint");
      for (Element endpoint : endpoints) {
        advertised.add(scheme + "::" + value + " via " + endpoint.getAttribute("transportProfile"));
      }
      if (endpoints.isEmpty()) advertised.add(scheme + "::" + value + " via no endpoint");
      if (!scheme.equalsIgnoreCase(processScheme) || !value.equals(processValue)) continue;
      for (Element endpoint : endpoints) {
        if (!transport.equals(endpoint.getAttribute("transportProfile"))) continue;
        String inactive = inactiveReason(endpoint, now);
        if (inactive != null) {
          advertised.add(scheme + "::" + value + " endpoint " + inactive);
          continue;
        }
        return matched(metadata, participant, advertisedDocument, id, endpoint, transport, signature);
      }
    }
    return missing(metadata, "no active endpoint for the required process and transport profile",
        documentScheme, documentValue, processScheme, processValue, transport, advertised);
  }

  private static AdapterResult matched(
      AdapterResult metadata,
      Element participant,
      Element documentId,
      Element processId,
      Element endpoint,
      String transport,
      SmpSignature.Result signature) {
    Map<String, String> outputs = new LinkedHashMap<>();
    if (participant != null) {
      outputs.put("participantIdentifier", text(participant));
      outputs.put("participantScheme", participant.getAttribute("scheme"));
    }
    outputs.put("documentIdentifier", text(documentId));
    outputs.put("documentIdentifierScheme", documentId.getAttribute("scheme"));
    outputs.put("processIdentifier", text(processId));
    outputs.put("processIdentifierScheme", processId.getAttribute("scheme"));
    outputs.put("transportProfile", transport);
    Element address = first(first(endpoint, WSA, "EndpointReference"), WSA, "Address");
    if (address != null) outputs.put("endpointUrl", text(address));
    copy(endpoint, "ServiceActivationDate", "serviceActivationDate", outputs);
    copy(endpoint, "ServiceExpirationDate", "serviceExpirationDate", outputs);
    Element certificate = first(endpoint, SMP, "Certificate");
    if (certificate == null || address == null) {
      return missing(metadata, "matched endpoint lacks an address or certificate",
          outputs.get("documentIdentifierScheme"), outputs.get("documentIdentifier"),
          outputs.get("processIdentifierScheme"), outputs.get("processIdentifier"), transport,
          List.of());
    }
    try {
      String normalized = text(certificate).replaceAll("\\s+", "");
      byte[] encoded = Base64.getDecoder().decode(normalized);
      CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(encoded));
      outputs.put("receiverCertificateBase64", normalized);
      outputs.put("receiverCertificateSha256",
          HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(encoded)));
    } catch (Exception ex) {
      return new AdapterResult("INVALID_METADATA", metadata.statusCode(),
          "Matched endpoint certificate is not a valid X.509 certificate", metadata.headers(),
          metadata.duration(), metadata.evidence());
    }
    outputs.put("smpSignature", signature.status().name());
    if (signature.signerSha256() != null) {
      outputs.put("smpSignerCertificateSha256", signature.signerSha256());
    }
    outputs.put("capability", "VERIFIED");
    List<Evidence> evidence = new ArrayList<>(metadata.evidence());
    evidence.add(new Evidence("smp.capability", Instant.now(), Map.of(
        "verdict", "VERIFIED",
        "documentIdentifier", outputs.get("documentIdentifierScheme") + "::" + outputs.get("documentIdentifier"),
        "processIdentifier", outputs.get("processIdentifierScheme") + "::" + outputs.get("processIdentifier"),
        "transportProfile", transport,
        "endpointUrl", outputs.get("endpointUrl"),
        "receiverCertificateSha256", outputs.get("receiverCertificateSha256"),
        "smpSignature", signature.status().name(),
        "smpSignerCertificateSha256", String.valueOf(signature.signerSha256()))));
    return new AdapterResult(
        "SUCCESS", metadata.statusCode(), metadata.body(), metadata.headers(), metadata.duration(),
        evidence, outputs);
  }

  /**
   * An invalid signature is always rejected. A missing signature is rejected only when the scenario
   * sets {@code requireSmpSignature}. A pinned {@code smpSignerCertificateSha256} must match the
   * signer.
   */
  private static AdapterResult signatureRejection(
      AdapterResult metadata, SmpSignature.Result signature, Map<String, Object> parameters) {
    boolean required = Boolean.parseBoolean(
        AdapterSupport.parameter(parameters, "requireSmpSignature", "false"));
    String pinned = AdapterSupport.parameter(parameters, "smpSignerCertificateSha256", null);
    String outcome = null;
    String reason = null;
    if (signature.status() == SmpSignature.Status.INVALID) {
      outcome = "SMP_SIGNATURE_INVALID";
      reason = signature.reason();
    } else if (signature.status() == SmpSignature.Status.ABSENT && (required || pinned != null)) {
      outcome = "SMP_SIGNATURE_MISSING";
      reason = "service metadata is not signed";
    } else if (pinned != null && !pinned.equalsIgnoreCase(signature.signerSha256())) {
      outcome = "SMP_SIGNATURE_UNTRUSTED";
      reason = "signer certificate sha256 " + signature.signerSha256() + " is not the pinned " + pinned;
    }
    if (outcome == null) return null;
    Map<String, Object> attributes = new LinkedHashMap<>();
    attributes.put("verdict", outcome);
    attributes.put("reason", reason);
    if (signature.signerSha256() != null) attributes.put("signerCertificateSha256", signature.signerSha256());
    if (signature.signerSubject() != null) attributes.put("signerSubject", signature.signerSubject());
    List<Evidence> evidence = new ArrayList<>(metadata.evidence());
    evidence.add(new Evidence("smp.signature", Instant.now(), attributes));
    return new AdapterResult(
        outcome, metadata.statusCode(), outcome + ": " + reason, metadata.headers(),
        metadata.duration(), evidence, Map.of("capability", outcome));
  }

  private static AdapterResult missing(
      AdapterResult metadata,
      String reason,
      String documentScheme,
      String documentValue,
      String processScheme,
      String processValue,
      String transport,
      List<String> advertised) {
    String body = "CAPABILITY_MISSING: " + reason + "; required document " + documentScheme
        + "::" + documentValue + ", process " + processScheme + "::" + processValue
        + ", transport " + transport + "; advertised " + advertised;
    List<Evidence> evidence = new ArrayList<>(metadata.evidence());
    evidence.add(new Evidence("smp.capability", Instant.now(), Map.of(
        "verdict", "CAPABILITY_MISSING",
        "reason", reason,
        "requiredDocument", documentScheme + "::" + documentValue,
        "requiredProcess", processScheme + "::" + processValue,
        "requiredTransportProfile", transport,
        "advertised", List.copyOf(advertised))));
    return new AdapterResult(
        "CAPABILITY_MISSING", metadata.statusCode(), body, metadata.headers(), metadata.duration(),
        evidence, Map.of("capability", "CAPABILITY_MISSING"));
  }

  private static String inactiveReason(Element endpoint, Instant now) {
    Instant activation = instant(first(endpoint, SMP, "ServiceActivationDate"));
    Instant expiration = instant(first(endpoint, SMP, "ServiceExpirationDate"));
    if (activation != null && now.isBefore(activation)) return "not active before " + activation;
    if (expiration != null && !now.isBefore(expiration)) return "expired at " + expiration;
    return null;
  }

  private static Instant instant(Element element) {
    if (element == null) return null;
    String value = text(element);
    try {
      return OffsetDateTime.parse(value).toInstant();
    } catch (DateTimeParseException ex) {
      try {
        return Instant.parse(value.endsWith("Z") ? value : value + "Z");
      } catch (DateTimeParseException ignored) {
        return null;
      }
    }
  }

  private static void copy(Element parent, String name, String output, Map<String, String> outputs) {
    Element element = first(parent, SMP, name);
    if (element != null && !text(element).isEmpty()) outputs.put(output, text(element));
  }

  private static Document parse(String xml) throws Exception {
    DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
    factory.setNamespaceAware(true);
    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
    factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
    factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
    factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
    factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
    return factory.newDocumentBuilder()
        .parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
  }

  private static Element first(Element parent, String namespace, String localName) {
    if (parent == null) return null;
    var nodes = parent.getElementsByTagNameNS(namespace, localName);
    return nodes.getLength() == 0 ? null : (Element) nodes.item(0);
  }

  private static List<Element> all(Element parent, String namespace, String localName) {
    List<Element> elements = new ArrayList<>();
    var nodes = parent.getElementsByTagNameNS(namespace, localName);
    for (int i = 0; i < nodes.getLength(); i++) {
      Node node = nodes.item(i);
      if (node instanceof Element element) elements.add(element);
    }
    return elements;
  }

  private static String text(Element element) {
    String value = element == null ? null : element.getTextContent();
    return value == null ? "" : value.strip();
  }
}
