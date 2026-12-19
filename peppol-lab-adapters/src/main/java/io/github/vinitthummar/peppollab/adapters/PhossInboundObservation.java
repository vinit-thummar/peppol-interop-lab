package io.github.vinitthummar.peppollab.adapters;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.vinitthummar.peppollab.api.AdapterException;
import io.github.vinitthummar.peppollab.api.AdapterResult;
import io.github.vinitthummar.peppollab.api.Evidence;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Observes what a real phoss AP received for one SBDH instance identifier and compares it with
 * what the laboratory sent.
 *
 * <p>The inbound status comes from {@code GET /api/inbound/status/{sbdhInstanceID}}. The received
 * business message is the SBD file phoss AP wrote through its filesystem forwarder
 * ({@code {sbdh-instance-id}.xml}, flat layout) into a directory the lab can read. The comparison
 * covers the SBDH routing identifiers and the exclusive-C14N digest of the business document, the
 * same checks the embedded receiver uses. Only identifiers, digests and the status reach evidence.
 */
final class PhossInboundObservation {
  static final String ACTION = "phoss.inbound.observe";
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Map<String, String> EXPECTED = new LinkedHashMap<>();

  static {
    EXPECTED.put("sbdhSender", "expectedSender");
    EXPECTED.put("sbdhReceiver", "expectedReceiver");
    EXPECTED.put("sbdhDocumentType", "expectedDocumentType");
    EXPECTED.put("sbdhProcess", "expectedProcess");
    EXPECTED.put("businessDocumentC14nSha256", "expectedBusinessDocumentC14nSha256");
  }

  private PhossInboundObservation() {}

  static AdapterResult observe(
      HttpClient client,
      URI statusUri,
      Consumer<HttpRequest.Builder> authenticate,
      Path inboundDirectory,
      String instanceId,
      Map<String, Object> parameters,
      Duration timeout) throws AdapterException {
    if (!instanceId.matches("[A-Za-z0-9._-]{1,200}")) {
      throw new AdapterException("Unsupported SBDH instance identifier for inbound observation", false);
    }
    Instant started = Instant.now();
    Instant deadline = started.plus(timeout);
    JsonNode status = null;
    int lastStatusCode = -1;
    Path forwarded = inboundDirectory.resolve(instanceId + ".xml");
    while (Instant.now().isBefore(deadline)) {
      if (status == null) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(statusUri)
            .timeout(Duration.ofSeconds(5)).header("Accept", "application/json").GET();
        authenticate.accept(builder);
        try {
          HttpResponse<String> response =
              client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
          lastStatusCode = response.statusCode();
          if (response.statusCode() == 200) status = JSON.readTree(response.body());
        } catch (IOException ex) {
          lastStatusCode = -1;
        } catch (InterruptedException ex) {
          Thread.currentThread().interrupt();
          throw new AdapterException("Interrupted while observing phoss AP inbound", ex, true);
        }
      }
      if (status != null && Files.isRegularFile(forwarded)) break;
      pause();
    }
    Duration duration = Duration.between(started, Instant.now());
    if (status == null || !Files.isRegularFile(forwarded)) {
      String reason = status == null
          ? "phoss AP reported no inbound transaction (last HTTP status " + lastStatusCode + ")"
          : "phoss AP did not forward the received document to " + inboundDirectory;
      return new AdapterResult("INBOUND_NOT_OBSERVED", lastStatusCode > 0 ? lastStatusCode : null,
          "INBOUND_NOT_OBSERVED: " + reason + " within " + timeout.toSeconds() + "s",
          Map.of(), duration,
          List.of(new Evidence("phoss.inbound", Instant.now(), Map.of(
              "sbdhInstanceIdentifier", instanceId, "observed", false, "reason", reason))),
          Map.of("receiverCorrelation", "NOT_AVAILABLE"));
    }

    Map<String, String> observed;
    try {
      observed = PeppolBusinessEnvelope.read(Files.readAllBytes(forwarded)).values();
    } catch (IOException | com.helger.peppol.sbdh.PeppolSBDHDataReadException ex) {
      return new AdapterResult("CORRELATION_MISMATCH", 200,
          "CORRELATION_MISMATCH: phoss AP forwarded an SBD the lab cannot read ("
              + ex.getClass().getSimpleName() + ")",
          Map.of(), duration, List.of(), Map.of("receiverCorrelation", "MISMATCH"));
    }

    List<Map<String, Object>> checks = new ArrayList<>();
    List<String> mismatches = new ArrayList<>();
    compare("sbdhInstanceIdentifier", instanceId, observed.get("sbdhInstanceIdentifier"), false,
        checks, mismatches);
    EXPECTED.forEach((observedKey, parameter) -> {
      String expected = AdapterSupport.parameter(parameters, parameter, null);
      if (expected != null) {
        compare(observedKey, expected, observed.get(observedKey),
            observedKey.equals("sbdhSender") || observedKey.equals("sbdhReceiver"),
            checks, mismatches);
      }
    });

    String transactionStatus = text(status, "status");
    String verdict = mismatches.isEmpty() ? "VERIFIED" : "MISMATCH";
    Map<String, String> outputs = new LinkedHashMap<>();
    outputs.put("receiverCorrelation", verdict);
    outputs.put("sbdhInstanceIdentifier", instanceId);
    if (observed.get("businessDocumentC14nSha256") != null) {
      outputs.put("receiverBusinessDocumentC14nSha256", observed.get("businessDocumentC14nSha256"));
    }
    if (transactionStatus != null) outputs.put("phossInboundStatus", transactionStatus);
    outputs.put("businessAcceptance", "NOT_OBSERVED");

    Map<String, Object> inbound = new LinkedHashMap<>();
    inbound.put("sbdhInstanceIdentifier", instanceId);
    inbound.put("observed", true);
    for (String field : List.of("id", "status", "c4CountryCode", "receivedDT", "receptionDT")) {
      String value = text(status, field);
      if (value != null) inbound.put(field, value);
    }
    Map<String, Object> correlation = new LinkedHashMap<>();
    correlation.put("verdict", mismatches.isEmpty() ? verdict : "CORRELATION_MISMATCH");
    correlation.put("observer", "phoss-ap");
    correlation.put("checks", checks);
    if (!mismatches.isEmpty()) correlation.put("mismatches", List.copyOf(mismatches));

    String body = "phoss AP received sbdhInstanceIdentifier=" + instanceId
        + (transactionStatus == null ? "" : " status=" + transactionStatus)
        + "; correlation=" + verdict + " businessAcceptance=NOT_OBSERVED"
        + (mismatches.isEmpty() ? "" : "; " + String.join("; ", mismatches));
    return new AdapterResult(
        mismatches.isEmpty() ? "SUCCESS" : "CORRELATION_MISMATCH", 200, body, Map.of(), duration,
        List.of(new Evidence("phoss.inbound", Instant.now(), inbound),
            new Evidence("invoice.correlation", Instant.now(), correlation)),
        outputs);
  }

  static URI statusUri(URI base, String instanceId) {
    String root = base.toString().endsWith("/") ? base.toString() : base + "/";
    return URI.create(root + "api/inbound/status/"
        + URLEncoder.encode(instanceId, StandardCharsets.UTF_8) + "?includeArchive=true");
  }

  private static void compare(String name, String expected, String actual, boolean ignoreCase,
      List<Map<String, Object>> checks, List<String> mismatches) {
    boolean equal = actual != null
        && (ignoreCase ? expected.toLowerCase(Locale.ROOT).equals(actual.toLowerCase(Locale.ROOT))
            : expected.equals(actual));
    Map<String, Object> check = new LinkedHashMap<>();
    check.put("field", name);
    check.put("expected", expected);
    check.put("observed", actual == null ? "absent" : actual);
    check.put("equal", equal);
    checks.add(check);
    if (!equal) mismatches.add(name + " sent " + expected + " but phoss AP received " + actual);
  }

  private static String text(JsonNode node, String field) {
    if (node == null || !node.hasNonNull(field)) return null;
    JsonNode value = node.get(field);
    return value.isValueNode() ? value.asText() : null;
  }

  private static void pause() throws AdapterException {
    try {
      Thread.sleep(500);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new AdapterException("Interrupted while observing phoss AP inbound", ex, true);
    }
  }
}
