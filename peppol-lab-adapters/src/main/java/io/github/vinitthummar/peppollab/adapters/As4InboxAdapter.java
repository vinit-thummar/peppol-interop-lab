package io.github.vinitthummar.peppollab.adapters;

import io.github.vinitthummar.peppollab.api.AdapterContext;
import io.github.vinitthummar.peppollab.api.AdapterException;
import io.github.vinitthummar.peppollab.api.AdapterRequest;
import io.github.vinitthummar.peppollab.api.AdapterResult;
import io.github.vinitthummar.peppollab.api.Capability;
import io.github.vinitthummar.peppollab.api.Evidence;
import io.github.vinitthummar.peppollab.api.TargetAdapter;
import io.github.vinitthummar.peppollab.api.TargetConfig;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.naming.ldap.LdapName;
import javax.naming.ldap.Rdn;

/**
 * A laboratory AS4 inbox: a phase4 receiver with a configured Peppol TEST identity that a real
 * Access Point can send to, for example the Message Level Status (MLS) it returns to C2.
 *
 * <p>{@code as4.inbox.open} starts the receiver (once per target) and describes it for SMP
 * registration, including the MLS participant {@code 0242:<seat number>} derived from the
 * certificate's seat ID. {@code as4.inbox.await-mls} waits for an MLS that answers a given SBDH
 * instance identifier and checks it. Only identifiers and the response code are reported.
 *
 * <p>Target {@code baseUrl} is the URL the sender uses. Options: {@code listen} ({@code host:port},
 * default {@code 127.0.0.1} and the baseUrl port), {@code endpointPath} (default {@code /as4}),
 * {@code keyStore} and {@code trustCertificate} (paths or {@code file:} URIs), and {@code keyPassword}
 * and {@code keyAlias} (values or {@code env:}/{@code file:} references to the value).
 */
public final class As4InboxAdapter implements TargetAdapter {
  public static final String OPEN_ACTION = "as4.inbox.open";
  public static final String AWAIT_MLS_ACTION = "as4.inbox.await-mls";
  static final String MLS_DOCUMENT_TYPE =
      "busdox-docid-qns::urn:oasis:names:specification:ubl:schema:xsd:ApplicationResponse-2"
          + "::ApplicationResponse##urn:peppol:edec:mls:1.0::2.1";
  static final String MLS_PROCESS = "cenbii-procid-ubl::urn:peppol:edec:mls";
  private static final Pattern SEAT = Pattern.compile("P[A-Z]{2}([0-9]{6})");
  private static final Set<String> CODES = Set.of("AP", "AB", "RE");

  private final Map<String, Inbox> inboxes = new ConcurrentHashMap<>();

  private record Inbox(Phase4As4Fixture receiver, URI endpoint, X509Certificate certificate) {}

  @Override
  public String id() {
    return "as4-inbox";
  }

  @Override
  public Set<Capability> capabilities(TargetConfig target) {
    return Set.of(Capability.AS4_RECEIVE, Capability.EVIDENCE);
  }

  @Override
  public AdapterResult execute(TargetConfig target, AdapterRequest request, AdapterContext context)
      throws AdapterException {
    return switch (request.action()) {
      case OPEN_ACTION -> open(target);
      case AWAIT_MLS_ACTION -> awaitMls(target, request);
      default -> AdapterResult.skipped("Unsupported AS4 inbox action: " + request.action());
    };
  }

  private AdapterResult open(TargetConfig target) throws AdapterException {
    Inbox inbox = inbox(target, true);
    X509Certificate certificate = inbox.certificate();
    byte[] encoded;
    try {
      encoded = certificate.getEncoded();
    } catch (GeneralSecurityException ex) {
      throw new AdapterException("Cannot encode the inbox certificate", ex, true);
    }
    String fingerprint = PeppolBusinessEnvelope.sha256(encoded);
    Map<String, String> outputs = new LinkedHashMap<>();
    outputs.put("endpointUrl", inbox.endpoint().toString());
    outputs.put("transportProfile", "peppol-transport-as4-v2_0");
    outputs.put("receiverCertificateBase64", Base64.getEncoder().encodeToString(encoded));
    outputs.put("receiverCertificateSha256", fingerprint);
    String seatNumber = seatNumber(certificate);
    if (seatNumber != null) {
      outputs.put("mlsParticipantScheme", "iso6523-actorid-upis");
      outputs.put("mlsParticipantValue", "0242:" + seatNumber);
      outputs.put("mlsDocumentTypeScheme", "busdox-docid-qns");
      outputs.put("mlsDocumentTypeValue", MLS_DOCUMENT_TYPE.substring("busdox-docid-qns::".length()));
      outputs.put("mlsProcessScheme", "cenbii-procid-ubl");
      outputs.put("mlsProcessValue", MLS_PROCESS.substring("cenbii-procid-ubl::".length()));
    }
    return new AdapterResult("SUCCESS", null,
        "AS4 inbox " + inbox.endpoint() + " certificate sha256=" + fingerprint,
        Map.of(), Duration.ZERO,
        List.of(new Evidence("as4.inbox", Instant.now(), Map.of(
            "endpointUrl", inbox.endpoint().toString(),
            "receiverCertificateSha256", fingerprint))),
        outputs);
  }

  private AdapterResult awaitMls(TargetConfig target, AdapterRequest request)
      throws AdapterException {
    Inbox inbox = inbox(target, false);
    if (inbox == null) {
      throw new AdapterException("Open the AS4 inbox with " + OPEN_ACTION + " first", false);
    }
    String answers = AdapterSupport.parameter(request.parameters(), "sbdhInstanceIdentifier", null);
    if (answers == null || answers.isBlank()) {
      throw new AdapterException(AWAIT_MLS_ACTION + " requires 'sbdhInstanceIdentifier'", false);
    }
    String expectedCode = AdapterSupport.parameter(request.parameters(), "expectedResponseCode", null);
    if (expectedCode != null && !CODES.contains(expectedCode)) {
      throw new AdapterException("expectedResponseCode must be AP, AB, or RE", false);
    }

    Instant started = Instant.now();
    Instant deadline = started.plus(request.timeout());
    Phase4As4Fixture.ReceivedMessage found = null;
    Map<String, String> mls = null;
    int unrelated = 0;
    while (found == null && Instant.now().isBefore(deadline)) {
      unrelated = 0;
      for (Phase4As4Fixture.ReceivedMessage message : inbox.receiver().received()) {
        Map<String, String> values = readMls(message.payload());
        if (values != null && answers.equals(values.get("documentReference"))) {
          found = message;
          mls = values;
          break;
        }
        unrelated++;
      }
      if (found == null) pause();
    }
    Duration duration = Duration.between(started, Instant.now());
    if (found == null) {
      String reason = "no MLS answering " + answers + " arrived at " + inbox.endpoint()
          + " within " + request.timeout().toSeconds() + "s"
          + (unrelated == 0 ? "" : " (" + unrelated + " other message(s) arrived)");
      return new AdapterResult("MLS_NOT_OBSERVED", null, "MLS_NOT_OBSERVED: " + reason, Map.of(),
          duration,
          List.of(new Evidence("as4.inbox.mls", Instant.now(), Map.of(
              "answers", answers, "observed", false, "reason", reason))),
          Map.of("mlsObservation", "NOT_OBSERVED"));
    }

    Map<String, String> routing = found.routing();
    List<String> mismatches = new ArrayList<>();
    List<Map<String, Object>> checks = new ArrayList<>();
    // Peppol AS4: eb:Action is the full document type identifier (scheme::value) and eb:Service
    // carries the process value with its scheme as the type attribute.
    check("as4Action", MLS_DOCUMENT_TYPE, routing.get("documentType"), checks, mismatches);
    check("as4Service", MLS_PROCESS.substring("cenbii-procid-ubl::".length()),
        routing.get("process"), checks, mismatches);
    check("as4ServiceType", "cenbii-procid-ubl", routing.get("processType"), checks, mismatches);
    check("sbdhDocumentType", MLS_DOCUMENT_TYPE, mls.get("sbdhDocumentType"), checks, mismatches);
    check("rootElement", "ApplicationResponse", mls.get("rootElement"), checks, mismatches);
    check("customizationId", PhossMlsObservation.MLS_CUSTOMIZATION_ID, mls.get("customizationId"),
        checks, mismatches);
    check("profileId", PhossMlsObservation.MLS_PROFILE_ID, mls.get("profileId"), checks, mismatches);
    check("documentReference", answers, mls.get("documentReference"), checks, mismatches);
    if (!CODES.contains(mls.get("responseCode"))) {
      check("responseCode", "AP, AB, or RE", mls.get("responseCode"), checks, mismatches);
    }
    if (expectedCode != null) {
      check("expectedResponseCode", expectedCode, mls.get("responseCode"), checks, mismatches);
    }

    String observation = mismatches.isEmpty() ? "VERIFIED" : "MISMATCH";
    Map<String, String> outputs = new LinkedHashMap<>();
    outputs.put("mlsObservation", observation);
    if (mls.get("responseCode") != null) outputs.put("mlsResponseCode", mls.get("responseCode"));
    if (mls.get("sbdhInstanceIdentifier") != null) {
      outputs.put("mlsSbdhInstanceIdentifier", mls.get("sbdhInstanceIdentifier"));
    }
    outputs.put("mlsTransmissionStatus", "received");
    outputs.put("mlsAs4MessageId", found.messageId());

    Map<String, Object> evidence = new LinkedHashMap<>();
    evidence.put("answers", answers);
    evidence.put("as4MessageId", found.messageId());
    evidence.put("responseCode", mls.get("responseCode"));
    evidence.put("mlsSender", mls.get("sender"));
    evidence.put("mlsReceiver", mls.get("receiver"));
    evidence.put("as4FromPartyId", routing.get("fromPartyId"));
    evidence.put("as4ToPartyId", routing.get("toPartyId"));
    evidence.put("signatureAndDecryption", "verified by phase4 before the payload was accepted");
    evidence.put("checks", checks);
    if (!mismatches.isEmpty()) evidence.put("mismatches", List.copyOf(mismatches));
    evidence.values().removeIf(java.util.Objects::isNull);

    String body = "MLS " + mls.get("responseCode") + " for sbdhInstanceIdentifier=" + answers
        + " received over AS4 at " + inbox.endpoint() + "; mls=" + observation
        + (mismatches.isEmpty() ? "" : "; " + String.join("; ", mismatches));
    return new AdapterResult(mismatches.isEmpty() ? "SUCCESS" : "MLS_MISMATCH", 200, body,
        Map.of(), duration, List.of(new Evidence("as4.inbox.mls", Instant.now(), evidence)),
        outputs);
  }

  /** Returns the MLS fields of an SBD payload, or null when it is not an MLS. */
  private static Map<String, String> readMls(byte[] payload) {
    if (!PeppolBusinessEnvelope.isEnvelope(payload)) return null;
    try {
      Map<String, String> values = PhossMlsObservation.read(payload).values();
      return "ApplicationResponse".equals(values.get("rootElement")) ? values : null;
    } catch (Exception ex) {
      return null;
    }
  }

  private Inbox inbox(TargetConfig target, boolean start) throws AdapterException {
    String key = target.baseUrl() + "|" + target.options().getOrDefault("listen", "");
    Inbox existing = inboxes.get(key);
    if (existing != null || !start) return existing;
    synchronized (inboxes) {
      existing = inboxes.get(key);
      if (existing != null) return existing;
      Inbox created = startInbox(target);
      inboxes.put(key, created);
      return created;
    }
  }

  private static Inbox startInbox(TargetConfig target) throws AdapterException {
    URI base = target.baseUrl();
    if (base == null || base.getHost() == null || !"http".equals(base.getScheme())
        && !"https".equals(base.getScheme())) {
      throw new AdapterException("AS4 inbox baseUrl must be an absolute http(s) URL", false);
    }
    String endpointPath = target.options().getOrDefault("endpointPath", "/as4");
    URI endpoint = AdapterSupport.resolve(target, endpointPath);
    InetSocketAddress bind = listenAddress(target);

    char[] password = null;
    try {
      Path keyStore = pathOption(target, "keyStore");
      String alias = required(target, "keyAlias");
      password = required(target, "keyPassword").toCharArray();
      X509Certificate trust = certificate(pathOption(target, "trustCertificate"));
      X509Certificate own = ownCertificate(keyStore, alias, password);
      EphemeralPhase4CryptoFactory crypto =
          EphemeralPhase4CryptoFactory.load(keyStore, alias, password, trust);
      Phase4As4Fixture receiver = Phase4As4Fixture.start(crypto, bind);
      return new Inbox(receiver, endpoint, own);
    } catch (IOException | GeneralSecurityException | RuntimeException ex) {
      throw new AdapterException("Cannot start the AS4 inbox: " + diagnostic(ex), ex, true);
    } finally {
      if (password != null) Arrays.fill(password, '\0');
    }
  }

  static InetSocketAddress listenAddress(TargetConfig target) throws AdapterException {
    String listen = target.options().get("listen");
    int defaultPort = target.baseUrl().getPort() > 0 ? target.baseUrl().getPort()
        : "https".equals(target.baseUrl().getScheme()) ? 443 : 80;
    if (listen == null || listen.isBlank()) return new InetSocketAddress("127.0.0.1", defaultPort);
    int colon = listen.lastIndexOf(':');
    try {
      if (colon <= 0) throw new NumberFormatException();
      return new InetSocketAddress(listen.substring(0, colon), Integer.parseInt(listen.substring(colon + 1)));
    } catch (RuntimeException ex) {
      throw new AdapterException("AS4 inbox option 'listen' must be host:port", false);
    }
  }

  /** The 6-digit seat number of a Peppol AP certificate (CN {@code PXX000000}), or null. */
  static String seatNumber(X509Certificate certificate) {
    try {
      for (Rdn rdn : new LdapName(certificate.getSubjectX500Principal().getName()).getRdns()) {
        if ("CN".equalsIgnoreCase(rdn.getType())) {
          Matcher matcher = SEAT.matcher(String.valueOf(rdn.getValue()));
          if (matcher.matches()) return matcher.group(1);
        }
      }
    } catch (Exception ex) {
      return null;
    }
    return null;
  }

  private static X509Certificate ownCertificate(Path keyStore, String alias, char[] password)
      throws IOException, GeneralSecurityException {
    KeyStore store = KeyStore.getInstance("PKCS12");
    try (InputStream input = Files.newInputStream(keyStore)) {
      store.load(input, password);
    }
    if (!(store.getCertificate(alias) instanceof X509Certificate certificate)) {
      throw new GeneralSecurityException("No certificate for alias '" + alias + "'");
    }
    return certificate;
  }

  /** A file option: a path or a {@code file:} URI naming the file itself (not its content). */
  private static Path pathOption(TargetConfig target, String name) throws AdapterException {
    String configured = target.options().get(name);
    if (configured == null || configured.isBlank()) {
      throw new AdapterException("AS4 inbox option '" + name + "' is required", false);
    }
    try {
      return configured.startsWith("file:") ? Path.of(URI.create(configured)) : Path.of(configured);
    } catch (RuntimeException ex) {
      throw new AdapterException("AS4 inbox option '" + name + "' is not a valid path", false);
    }
  }

  /** A value option that may also be an {@code env:} or {@code file:} reference to the value. */
  private static String required(TargetConfig target, String name) throws AdapterException {
    String configured = target.options().get(name);
    if (configured == null || configured.isBlank()) {
      throw new AdapterException("AS4 inbox option '" + name + "' is required", false);
    }
    String value = configured.startsWith("env:") || configured.startsWith("file:")
        ? AdapterSupport.secret(configured).strip()
        : configured;
    if (value.isBlank()) throw new AdapterException("AS4 inbox option '" + name + "' is empty", false);
    return value;
  }

  private static X509Certificate certificate(Path path) throws IOException, GeneralSecurityException {
    try (InputStream input = Files.newInputStream(path)) {
      return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(input);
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

  private static void pause() throws AdapterException {
    try {
      Thread.sleep(250);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new AdapterException("Interrupted while waiting for the MLS", ex, true);
    }
  }

  private static String diagnostic(Exception ex) {
    return ex.getMessage() == null || ex.getMessage().isBlank()
        ? ex.getClass().getSimpleName() : ex.getMessage();
  }

  @Override
  public void cleanup(TargetConfig target, AdapterContext context) {
    String key = target.baseUrl() + "|" + target.options().getOrDefault("listen", "");
    Inbox inbox = inboxes.remove(key);
    if (inbox != null) inbox.receiver().close();
  }

  @Override
  public void close() {
    inboxes.values().forEach(inbox -> inbox.receiver().close());
    inboxes.clear();
  }
}
