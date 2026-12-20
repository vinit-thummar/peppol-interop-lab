package io.github.vinitthummar.peppollab.adapters;

import io.github.vinitthummar.peppollab.api.AdapterResult;
import io.github.vinitthummar.peppollab.api.Evidence;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Invoice-aware AS4 delivery: the validated business document is wrapped in a Peppol SBDH built
 * from the validated identifiers, sent, and then correlated with what the receiver observed.
 *
 * <p>Correlation has three independent links: the bytes handed to AS4 are the bytes that were
 * validated ({@code expectedDocumentSha256}); the AS4 receipt references the transmitted message
 * (verified by the transport layer); and the receiver's SBDH instance identifier, routing
 * identifiers, and canonical business-document digest equal those that were sent. An AS4 receipt
 * says nothing about business acceptance, which is recorded separately as not observed.
 */
final class InvoiceDelivery {
  private final byte[] envelope;
  private final PeppolBusinessEnvelope.Routing routing;
  private final String documentSha256;
  private final String canonicalSha256;
  private final AdapterResult digestMismatch;

  private InvoiceDelivery(
      byte[] envelope,
      PeppolBusinessEnvelope.Routing routing,
      String documentSha256,
      String canonicalSha256,
      AdapterResult digestMismatch) {
    this.envelope = envelope;
    this.routing = routing;
    this.documentSha256 = documentSha256;
    this.canonicalSha256 = canonicalSha256;
    this.digestMismatch = digestMismatch;
  }

  /** Returns null unless the step carries a business document to deliver. */
  static InvoiceDelivery from(Map<String, Object> parameters) throws IOException {
    String encoded = AdapterSupport.parameter(parameters, "businessDocumentBase64", null);
    if (encoded == null) return null;
    byte[] document;
    try {
      document = Base64.getDecoder().decode(encoded);
    } catch (IllegalArgumentException ex) {
      throw new IOException("businessDocumentBase64 is not valid Base64");
    }
    String actual = PeppolBusinessEnvelope.sha256(document);
    String expected = AdapterSupport.parameter(parameters, "expectedDocumentSha256", null);
    PeppolBusinessEnvelope.Routing routing = new PeppolBusinessEnvelope.Routing(
        required(parameters, "senderParticipant"),
        required(parameters, "receiverParticipant"),
        required(parameters, "documentTypeIdentifier"),
        required(parameters, "processIdentifier"),
        required(parameters, "countryC1"),
        AdapterSupport.parameter(parameters, "sbdhInstanceIdentifier", UUID.randomUUID().toString()),
        AdapterSupport.parameter(parameters, "mlsType", null));
    if (expected != null && !expected.equalsIgnoreCase(actual)) {
      return new InvoiceDelivery(null, routing, actual, null, new AdapterResult(
          "CORRELATION_MISMATCH",
          null,
          "Refusing to send: document sha256 " + actual
              + " differs from the validated document sha256 " + expected,
          Map.of(),
          Duration.ZERO,
          List.of(new Evidence("invoice.correlation", Instant.now(), Map.of(
              "verdict", "CORRELATION_MISMATCH",
              "stage", "before-send",
              "documentSha256", actual,
              "expectedDocumentSha256", expected)))));
    }
    return new InvoiceDelivery(
        PeppolBusinessEnvelope.wrap(document, routing),
        routing,
        actual,
        PeppolBusinessEnvelope.canonicalSha256(document),
        null);
  }

  AdapterResult digestMismatch() {
    return digestMismatch;
  }

  byte[] envelope() {
    return envelope.clone();
  }

  PeppolBusinessEnvelope.Routing routing() {
    return routing;
  }

  String processScheme() {
    return routing.process().substring(0, routing.process().indexOf("::"));
  }

  String processValue() {
    return participantValue(routing.process());
  }

  String participantValue(String identifier) {
    return identifier.substring(identifier.indexOf("::") + 2);
  }

  /**
   * Adds correlation evidence to a successful, receipt-verified exchange.
   *
   * @param observed receiver observation, or null when the target exposes none
   */
  AdapterResult correlate(AdapterResult delivered, Map<String, String> observed) {
    Map<String, String> outputs = new LinkedHashMap<>(delivered.outputs());
    outputs.put("documentSha256", documentSha256);
    outputs.put("businessDocumentC14nSha256", canonicalSha256);
    outputs.put("sbdhInstanceIdentifier", routing.instanceIdentifier());
    if (routing.mlsType() != null) outputs.put("mlsTypeRequested", routing.mlsType());
    outputs.put("businessAcceptance", "NOT_OBSERVED");

    List<String> mismatches = new ArrayList<>();
    Map<String, Object> checks = new LinkedHashMap<>();
    if (observed == null) {
      outputs.put("receiverCorrelation", "NOT_AVAILABLE");
    } else if (observed.containsKey("sbdhError")) {
      mismatches.add("receiver rejected the SBDH: " + observed.get("sbdhError"));
    } else {
      check(checks, mismatches, "sbdhInstanceIdentifier", routing.instanceIdentifier(),
          observed.get("sbdhInstanceIdentifier"), false);
      check(checks, mismatches, "sbdhSender", routing.sender(), observed.get("sbdhSender"), true);
      check(checks, mismatches, "sbdhReceiver", routing.receiver(), observed.get("sbdhReceiver"), true);
      check(checks, mismatches, "sbdhDocumentType", routing.documentType(),
          observed.get("sbdhDocumentType"), false);
      check(checks, mismatches, "sbdhProcess", routing.process(), observed.get("sbdhProcess"), false);
      check(checks, mismatches, "businessDocumentC14nSha256", canonicalSha256,
          observed.get("businessDocumentC14nSha256"), false);
      outputs.put("receiverCorrelation", mismatches.isEmpty() ? "VERIFIED" : "MISMATCH");
      if (observed.get("businessDocumentC14nSha256") != null) {
        outputs.put("receiverBusinessDocumentC14nSha256", observed.get("businessDocumentC14nSha256"));
      }
    }

    List<Evidence> evidence = new ArrayList<>(delivered.evidence());
    Map<String, Object> correlation = new LinkedHashMap<>();
    correlation.put("verdict", mismatches.isEmpty()
        ? outputs.get("receiverCorrelation") : "CORRELATION_MISMATCH");
    correlation.put("documentSha256", documentSha256);
    correlation.put("businessDocumentC14nSha256", canonicalSha256);
    correlation.put("sbdhInstanceIdentifier", routing.instanceIdentifier());
    correlation.put("checks", checks);
    if (!mismatches.isEmpty()) correlation.put("mismatches", List.copyOf(mismatches));
    evidence.add(new Evidence("invoice.correlation", Instant.now(), correlation));
    evidence.add(new Evidence("business.acceptance", Instant.now(), Map.of(
        "status", "NOT_OBSERVED",
        "note", "The AS4 receipt proves transport receipt only; no Invoice Response or MLS "
            + "was exchanged in this route")));

    String body = delivered.body() + "; correlation="
        + (mismatches.isEmpty() ? outputs.get("receiverCorrelation") : "MISMATCH")
        + " sbdhInstanceIdentifier=" + routing.instanceIdentifier()
        + " businessAcceptance=NOT_OBSERVED";
    if (!mismatches.isEmpty()) body += "; " + String.join("; ", mismatches);
    return new AdapterResult(
        mismatches.isEmpty() ? delivered.outcome() : "CORRELATION_MISMATCH",
        delivered.statusCode(),
        body,
        delivered.headers(),
        delivered.duration(),
        evidence,
        outputs);
  }

  private static void check(
      Map<String, Object> checks,
      List<String> mismatches,
      String name,
      String sent,
      String observed,
      boolean caseInsensitive) {
    boolean equal = observed != null && (caseInsensitive
        ? sent.toLowerCase(Locale.ROOT).equals(observed.toLowerCase(Locale.ROOT))
        : sent.equals(observed));
    checks.put(name, equal ? "MATCH" : "MISMATCH");
    if (!equal) mismatches.add(name + " sent '" + sent + "' but receiver observed '" + observed + "'");
  }

  private static String required(Map<String, Object> parameters, String name) throws IOException {
    String value = AdapterSupport.parameter(parameters, name, null);
    if (value == null || value.isBlank()) {
      throw new IOException("Invoice delivery requires '" + name + "'");
    }
    return value;
  }
}
