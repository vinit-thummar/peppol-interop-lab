package io.github.vinitthummar.peppollab.adapters;

import io.github.vinitthummar.peppollab.api.*;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

public final class StandardSmpAdapter implements TargetAdapter {
  private static final String PEPPOL_SMP_NAMESPACE =
      "http://busdox.org/serviceMetadata/publishing/1.0/";
  private final HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

  @Override public String id() { return "standard-smp"; }

  @Override public Set<Capability> capabilities(TargetConfig target) {
    return Set.of(Capability.SMP_LOOKUP, Capability.EVIDENCE);
  }

  @Override public List<DoctorCheck> doctor(TargetConfig target, AdapterContext context) {
    return AdapterSupport.httpEndpointChecks(client, target, "SMP endpoint");
  }

  @Override
  public AdapterResult execute(TargetConfig target, AdapterRequest request, AdapterContext context)
      throws AdapterException {
    if (!"smp.get".equals(request.action())) return AdapterResult.skipped("Unsupported SMP action: " + request.action());
    String path = lookupPath(request);
    URI baseUrl = URI.create(AdapterSupport.parameter(
        request.parameters(), "baseUrl", target.baseUrl().toString()));
    HttpRequest httpRequest = HttpRequest.newBuilder(AdapterSupport.resolve(
            new TargetConfig(target.adapter(), baseUrl, target.options()), path))
        .timeout(request.timeout()).header("Accept", "application/xml").GET().build();
    AdapterResult result = AdapterSupport.send(client, httpRequest);
    if (!successful(result)) return result;
    AdapterResult validated = validateMetadata(result);
    return "SUCCESS".equals(validated.outcome()) && SmpCapability.requested(request.parameters())
        ? SmpCapability.check(validated, request.parameters())
        : validated;
  }

  private static String lookupPath(AdapterRequest request) throws AdapterException {
    String explicit = AdapterSupport.parameter(request.parameters(), "path", null);
    if (explicit != null) return explicit;

    String participantScheme = requiredParameter(request, "participantScheme");
    String participantValue = requiredParameter(request, "participantValue");
    String path = "/" + pathSegment(participantScheme + "::" + participantValue);
    String documentValue = AdapterSupport.parameter(request.parameters(), "documentValue", null);
    if (documentValue == null) return path;
    String documentScheme = requiredParameter(request, "documentScheme");
    return path + "/services/" + pathSegment(documentScheme + "::" + documentValue);
  }

  static AdapterResult validateMetadata(AdapterResult result) {
    try {
      DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
      factory.setNamespaceAware(true);
      factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
      factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
      factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
      var builder = factory.newDocumentBuilder();
      builder.setErrorHandler(new DefaultHandler() {
        @Override public void error(org.xml.sax.SAXParseException ex) throws SAXException {
          throw ex;
        }

        @Override public void fatalError(org.xml.sax.SAXParseException ex) throws SAXException {
          throw ex;
        }
      });
      var document = builder.parse(
          new ByteArrayInputStream(result.body().getBytes(StandardCharsets.UTF_8)));
      String root = document.getDocumentElement().getLocalName();
      if (!Set.of("ServiceGroup", "SignedServiceMetadata").contains(root)) {
        return invalid(result, "Unexpected SMP document root '" + root + "'");
      }
      String namespace = document.getDocumentElement().getNamespaceURI();
      if (!PEPPOL_SMP_NAMESPACE.equals(namespace)) {
        return invalid(result, "Unexpected SMP document namespace '" + namespace + "'");
      }
      return withOutputs(result, document);
    } catch (Exception ex) {
      return invalid(result, "Malformed SMP XML: " + ex.getMessage());
    }
  }

  private static AdapterResult withOutputs(AdapterResult result, org.w3c.dom.Document document)
      throws Exception {
    Map<String, String> outputs = new LinkedHashMap<>();
    copyFirst(document, outputs, "ParticipantIdentifier", "participantIdentifier");
    copyFirst(document, outputs, "DocumentIdentifier", "documentIdentifier");
    copyFirst(document, outputs, "ProcessIdentifier", "processIdentifier");
    copyFirst(document, outputs, "Address", "endpointUrl");
    copyFirst(document, outputs, "ServiceActivationDate", "serviceActivationDate");
    copyFirst(document, outputs, "ServiceExpirationDate", "serviceExpirationDate");

    var endpoints = document.getElementsByTagNameNS(PEPPOL_SMP_NAMESPACE, "Endpoint");
    if (endpoints.getLength() > 0) {
      String profile = ((org.w3c.dom.Element) endpoints.item(0)).getAttribute("transportProfile");
      if (!profile.isBlank()) outputs.put("transportProfile", profile);
    }

    String certificate = firstText(document, "Certificate");
    if (certificate != null) {
      String normalized = certificate.replaceAll("\\s+", "");
      byte[] encoded = Base64.getDecoder().decode(normalized);
      CertificateFactory.getInstance("X.509")
          .generateCertificate(new ByteArrayInputStream(encoded));
      outputs.put("receiverCertificateBase64", normalized);
      outputs.put("receiverCertificateSha256", HexFormat.of().formatHex(
          MessageDigest.getInstance("SHA-256").digest(encoded)));
    }
    return new AdapterResult(
        result.outcome(), result.statusCode(), result.body(), result.headers(), result.duration(),
        result.evidence(), outputs);
  }

  private static void copyFirst(
      org.w3c.dom.Document document, Map<String, String> outputs, String element, String output) {
    String value = firstText(document, element);
    if (value != null) outputs.put(output, value);
  }

  private static String firstText(org.w3c.dom.Document document, String localName) {
    var elements = document.getElementsByTagNameNS("*", localName);
    if (elements.getLength() == 0) return null;
    String value = elements.item(0).getTextContent();
    return value == null || value.isBlank() ? null : value.strip();
  }

  private static AdapterResult invalid(AdapterResult result, String reason) {
    return new AdapterResult(
        "INVALID_METADATA", result.statusCode(), reason, result.headers(), result.duration(),
        result.evidence());
  }

  private static String requiredParameter(AdapterRequest request, String name)
      throws AdapterException {
    String value = AdapterSupport.parameter(request.parameters(), name, null);
    if (value == null || value.isBlank()) {
      throw new AdapterException("Missing required parameter '" + name + "'", false);
    }
    return value;
  }

  private static String pathSegment(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
  }

  private static boolean successful(AdapterResult result) {
    return result.statusCode() != null
        && result.statusCode() >= 200
        && result.statusCode() < 300;
  }
}
