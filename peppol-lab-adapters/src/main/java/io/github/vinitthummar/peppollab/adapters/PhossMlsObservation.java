package io.github.vinitthummar.peppollab.adapters;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.helger.peppol.sbdh.PeppolSBDHData;
import com.helger.peppol.sbdh.PeppolSBDHDataReadException;
import com.helger.peppol.sbdh.PeppolSBDHDataReader;
import com.helger.peppolid.factory.PeppolIdentifierFactory;
import io.github.vinitthummar.peppollab.api.AdapterException;
import io.github.vinitthummar.peppollab.api.AdapterResult;
import io.github.vinitthummar.peppollab.api.Evidence;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * Observes the Peppol Message Level Status (MLS) a real phoss AP produced for a document the lab
 * sent.
 *
 * <p>phoss AP records the MLS response code of an inbound transaction in
 * {@code GET /api/inbound/status/{sbdhInstanceID}} ({@code mlsResponseCode},
 * {@code mlsOutboundTransactionID}). With {@code forwarding.mls-copy.*} configured it also writes a
 * copy of every MLS it creates. This observation finds the copy whose
 * {@code DocumentResponse/DocumentReference/ID} is the lab's SBDH instance identifier and checks
 * that it is a Peppol MLS ({@code urn:peppol:edec:mls:1.0}) answering that message with the code
 * phoss AP reports. It also reports the MLS transaction's own outbound status: an MLS that was
 * created is not the same as an MLS that reached the sender.
 */
final class PhossMlsObservation {
  static final String ACTION = "phoss.mls.observe";
  static final String MLS_CUSTOMIZATION_ID = "urn:peppol:edec:mls:1.0";
  static final String MLS_PROFILE_ID = "urn:peppol:edec:mls";
  private static final String CAC =
      "urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2";
  private static final String CBC =
      "urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2";
  private static final Set<String> CODES = Set.of("AP", "AB", "RE");
  private static final ObjectMapper JSON = new ObjectMapper();

  private PhossMlsObservation() {}

  /** One MLS copy as the lab reads it: identifiers and the response code only. */
  record Mls(Map<String, String> values) {}

  static AdapterResult observe(
      HttpClient client,
      URI base,
      Consumer<HttpRequest.Builder> authenticate,
      Path mlsDirectory,
      String instanceId,
      String expectedCode,
      Duration timeout) throws AdapterException {
    if (!instanceId.matches("[A-Za-z0-9._-]{1,200}")) {
      throw new AdapterException("Unsupported SBDH instance identifier for MLS observation", false);
    }
    if (expectedCode != null && !CODES.contains(expectedCode)) {
      throw new AdapterException("expectedResponseCode must be AP, AB, or RE", false);
    }
    URI statusUri = PhossInboundObservation.statusUri(base, instanceId);
    Instant started = Instant.now();
    Instant deadline = started.plus(timeout);
    String code = null;
    String mlsTransaction = null;
    Mls copy = null;
    Set<Path> unreadable = new HashSet<>();
    Set<Path> seen = new HashSet<>();
    while (Instant.now().isBefore(deadline)) {
      if (code == null) {
        JsonNode status = get(client, statusUri, authenticate);
        code = text(status, "mlsResponseCode");
        mlsTransaction = text(status, "mlsOutboundTransactionID");
      }
      if (copy == null) copy = findCopy(mlsDirectory, instanceId, seen, unreadable);
      if (code != null && copy != null) break;
      pause();
    }
    Duration duration = Duration.between(started, Instant.now());

    if (code == null || copy == null) {
      String reason;
      if (code == null) {
        reason = "phoss AP recorded no MLS for this message";
      } else if (mlsTransaction == null) {
        reason = "phoss AP recorded MLS code " + code + " but created no MLS. Was the message sent"
            + " with MLS_TYPE=ALWAYS_SEND?";
      } else {
        reason = "phoss AP created MLS transaction " + mlsTransaction + " (" + code
            + ") but no MLS copy reached " + mlsDirectory;
      }
      Map<String, String> outputs = new LinkedHashMap<>();
      outputs.put("mlsObservation", "NOT_OBSERVED");
      if (code != null) outputs.put("mlsResponseCode", code);
      return new AdapterResult("MLS_NOT_OBSERVED", null,
          "MLS_NOT_OBSERVED: " + reason + " within " + timeout.toSeconds() + "s"
              + (unreadable.isEmpty() ? "" : "; " + unreadable.size() + " unreadable MLS file(s)"),
          Map.of(), duration,
          List.of(new Evidence("phoss.mls", Instant.now(), Map.of(
              "sbdhInstanceIdentifier", instanceId, "observed", false, "reason", reason))),
          outputs);
    }

    Map<String, String> mls = copy.values();
    List<String> mismatches = new ArrayList<>();
    List<Map<String, Object>> checks = new ArrayList<>();
    check("rootElement", "ApplicationResponse", mls.get("rootElement"), checks, mismatches);
    check("customizationId", MLS_CUSTOMIZATION_ID, mls.get("customizationId"), checks, mismatches);
    check("profileId", MLS_PROFILE_ID, mls.get("profileId"), checks, mismatches);
    check("documentReference", instanceId, mls.get("documentReference"), checks, mismatches);
    check("responseCode", code, mls.get("responseCode"), checks, mismatches);
    if (expectedCode != null) {
      check("expectedResponseCode", expectedCode, mls.get("responseCode"), checks, mismatches);
    }

    String transmission = null;
    if (mlsTransaction != null) {
      JsonNode outbound = get(client, outboundUri(base, mlsTransaction), authenticate);
      transmission = text(outbound, "status");
    }

    Map<String, String> outputs = new LinkedHashMap<>();
    outputs.put("mlsObservation", mismatches.isEmpty() ? "VERIFIED" : "MISMATCH");
    outputs.put("mlsResponseCode", mls.getOrDefault("responseCode", code));
    // phoss AP 0.15 writes the copy as the bare ApplicationResponse, without its SBDH.
    if (mls.containsKey("sbdhInstanceIdentifier")) {
      outputs.put("mlsSbdhInstanceIdentifier", mls.get("sbdhInstanceIdentifier"));
    }
    if (transmission != null) outputs.put("mlsTransmissionStatus", transmission);

    Map<String, Object> evidence = new LinkedHashMap<>();
    evidence.put("answers", instanceId);
    evidence.put("responseCode", mls.get("responseCode"));
    evidence.put("phossResponseCode", code);
    evidence.put("mlsSender", mls.get("sender"));
    evidence.put("mlsReceiver", mls.get("receiver"));
    evidence.put("mlsSbdhInstanceIdentifier", mls.get("sbdhInstanceIdentifier"));
    evidence.put("mlsDocumentType", mls.get("sbdhDocumentType"));
    if (mlsTransaction != null) evidence.put("mlsOutboundTransactionID", mlsTransaction);
    if (transmission != null) evidence.put("mlsTransmissionStatus", transmission);
    evidence.put("checks", checks);
    if (!mismatches.isEmpty()) evidence.put("mismatches", List.copyOf(mismatches));
    // Evidence attributes are copied with Map.copyOf, which rejects null values.
    evidence.values().removeIf(java.util.Objects::isNull);

    String body = "phoss AP created MLS " + mls.get("responseCode") + " for sbdhInstanceIdentifier="
        + instanceId + "; mls=" + outputs.get("mlsObservation")
        + (transmission == null ? "" : " transmission=" + transmission)
        + (mismatches.isEmpty() ? "" : "; " + String.join("; ", mismatches));
    return new AdapterResult(mismatches.isEmpty() ? "SUCCESS" : "MLS_MISMATCH", 200, body,
        Map.of(), duration, List.of(new Evidence("phoss.mls", Instant.now(), evidence)), outputs);
  }

  /**
   * Reads an MLS copy, either as an SBD or as the bare ApplicationResponse. Only identifiers and
   * the response code are kept.
   */
  static Mls read(byte[] copy) throws IOException, PeppolSBDHDataReadException {
    Map<String, String> values = new LinkedHashMap<>();
    Element root;
    if (PeppolBusinessEnvelope.isEnvelope(copy)) {
      PeppolSBDHData data = new PeppolSBDHDataReader(PeppolIdentifierFactory.INSTANCE)
          .extractData(new ByteArrayInputStream(copy));
      root = data.getBusinessMessageNoClone();
      values.put("sbdhInstanceIdentifier", data.getInstanceIdentifier());
      values.put("sbdhDocumentType",
          data.getDocumentTypeScheme() + "::" + data.getDocumentTypeValue());
    } else {
      root = PeppolBusinessEnvelope.parse(copy);
    }
    values.put("rootElement", root.getLocalName());
    put(values, "customizationId", text(child(root, CBC, "CustomizationID")));
    put(values, "profileId", text(child(root, CBC, "ProfileID")));
    put(values, "sender", endpoint(child(root, CAC, "SenderParty")));
    put(values, "receiver", endpoint(child(root, CAC, "ReceiverParty")));
    Element response = child(root, CAC, "DocumentResponse");
    put(values, "responseCode", text(child(child(response, CAC, "Response"), CBC, "ResponseCode")));
    put(values, "documentReference", text(child(child(response, CAC, "DocumentReference"), CBC, "ID")));
    return new Mls(Map.copyOf(values));
  }

  static URI outboundUri(URI base, String transactionId) {
    String root = base.toString().endsWith("/") ? base.toString() : base + "/";
    return URI.create(root + "api/outbound/status-by-id/"
        + URLEncoder.encode(transactionId, StandardCharsets.UTF_8));
  }

  private static Mls findCopy(Path directory, String instanceId, Set<Path> seen, Set<Path> unreadable) {
    if (!Files.isDirectory(directory)) return null;
    try (DirectoryStream<Path> files = Files.newDirectoryStream(directory, "*.xml")) {
      for (Path file : files) {
        if (!seen.add(file)) continue;
        try {
          Mls mls = read(Files.readAllBytes(file));
          if (instanceId.equals(mls.values().get("documentReference"))) return mls;
        } catch (IOException | PeppolSBDHDataReadException | RuntimeException ex) {
          unreadable.add(file);
        }
      }
    } catch (IOException ex) {
      return null;
    }
    return null;
  }

  private static JsonNode get(HttpClient client, URI uri, Consumer<HttpRequest.Builder> authenticate)
      throws AdapterException {
    HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
        .timeout(Duration.ofSeconds(5)).header("Accept", "application/json").GET();
    authenticate.accept(builder);
    try {
      HttpResponse<String> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
      return response.statusCode() == 200 ? JSON.readTree(response.body()) : null;
    } catch (IOException ex) {
      return null;
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new AdapterException("Interrupted while observing the phoss AP MLS", ex, true);
    }
  }

  private static void check(String name, String expected, String actual,
      List<Map<String, Object>> checks, List<String> mismatches) {
    boolean equal = expected != null && expected.equals(actual);
    Map<String, Object> check = new LinkedHashMap<>();
    check.put("field", name);
    check.put("expected", expected);
    check.put("observed", actual == null ? "absent" : actual);
    check.put("equal", equal);
    checks.add(check);
    if (!equal) mismatches.add(name + " expected " + expected + " but the MLS has " + actual);
  }

  private static String endpoint(Element party) {
    Element endpoint = child(party, CBC, "EndpointID");
    String value = text(endpoint);
    if (value == null) return null;
    String scheme = endpoint.getAttribute("schemeID").strip();
    return scheme.isEmpty() ? value : scheme + ":" + value;
  }

  private static Element child(Element parent, String namespace, String localName) {
    if (parent == null) return null;
    for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
      if (node instanceof Element element && namespace.equals(element.getNamespaceURI())
          && localName.equals(element.getLocalName())) {
        return element;
      }
    }
    return null;
  }

  private static String text(Element element) {
    if (element == null) return null;
    String value = element.getTextContent();
    return value == null || value.isBlank() ? null : value.strip();
  }

  private static String text(JsonNode node, String field) {
    if (node == null || !node.hasNonNull(field)) return null;
    JsonNode value = node.get(field);
    return value.isValueNode() ? value.asText() : null;
  }

  private static void put(Map<String, String> values, String key, String value) {
    if (value != null) values.put(key, value);
  }

  private static void pause() throws AdapterException {
    try {
      Thread.sleep(500);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new AdapterException("Interrupted while observing the phoss AP MLS", ex, true);
    }
  }
}
