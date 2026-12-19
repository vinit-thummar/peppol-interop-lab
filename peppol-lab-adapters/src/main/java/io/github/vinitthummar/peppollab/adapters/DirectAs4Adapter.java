package io.github.vinitthummar.peppollab.adapters;

import com.helger.httpclient.HttpClientSettings;
import com.helger.phase4.CAS4;
import com.helger.phase4.attachment.AS4OutgoingAttachment;
import com.helger.phase4.ebms3header.Ebms3Error;
import com.helger.phase4.ebms3header.Ebms3SignalMessage;
import com.helger.phase4.messaging.http.HttpRetrySettings;
import com.helger.phase4.model.MessageProperty;
import com.helger.phase4.model.pmode.PMode;
import com.helger.phase4.profile.peppol.AS4PeppolProfileRegistarSPI;
import com.helger.phase4.profile.peppol.PeppolPMode;
import com.helger.phase4.sender.AS4Sender;
import com.helger.phase4.sender.EAS4UserMessageSendResult;
import com.helger.phase4.sender.IAS4SignalMessageValidationResultHandler;
import com.helger.phase4.util.Phase4Exception;
import io.github.vinitthummar.peppollab.api.AdapterContext;
import io.github.vinitthummar.peppollab.api.AdapterException;
import io.github.vinitthummar.peppollab.api.AdapterRequest;
import io.github.vinitthummar.peppollab.api.AdapterResult;
import io.github.vinitthummar.peppollab.api.Capability;
import io.github.vinitthummar.peppollab.api.DoctorCheck;
import io.github.vinitthummar.peppollab.api.Evidence;
import io.github.vinitthummar.peppollab.api.TargetAdapter;
import io.github.vinitthummar.peppollab.api.TargetConfig;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.hc.core5.util.Timeout;

/** Sends signed and encrypted Peppol-profiled AS4 messages and strictly verifies their receipts. */
public final class DirectAs4Adapter implements TargetAdapter {
  public static final String DESCRIBE_ACTION = "as4.receiver.describe";
  private static final String PROCESS_SCHEME = "cenbii-procid-ubl";
  private static final String PARTICIPANT_SCHEME = "iso6523-actorid-upis";
  private final HttpClient client = HttpClient.newHttpClient();

  @Override
  public String id() {
    return "direct-as4";
  }

  @Override
  public Set<Capability> capabilities(TargetConfig target) {
    return Set.of(Capability.AS4_SEND, Capability.EVIDENCE);
  }

  @Override
  public List<DoctorCheck> doctor(TargetConfig target, AdapterContext context) {
    List<DoctorCheck> checks = new ArrayList<>(
        AdapterSupport.httpEndpointChecks(client, target, "AS4 endpoint"));
    char[] password = null;
    try {
      String keyStoreReference = setting(
          target, context, "senderKeyStore", "fixture:pki-sender");
      String passwordReference = setting(
          target, context, "senderKeyPassword", "fixture:pki-password");
      String trustReference = setting(
          target, context, "trustCertificate", "fixture:pki-ca");
      String keyAlias = option(target, "senderKeyAlias", "sender");
      password = AdapterSupport.secret(passwordReference).toCharArray();
      try (EphemeralPhase4CryptoFactory ignored = EphemeralPhase4CryptoFactory.load(
          path(keyStoreReference), keyAlias, password, certificate(path(trustReference)))) {
        checks.add(new DoctorCheck(
            "AS4 sender identity", true, "keystore, alias, password, and trust anchor are valid"));
      }
    } catch (Exception ex) {
      checks.add(new DoctorCheck("AS4 sender identity", false, diagnostic(ex)));
    } finally {
      if (password != null) Arrays.fill(password, '\0');
    }

    try {
      String receiverReference = setting(
          target, context, "receiverCertificate", "fixture:pki-receiver-cert");
      certificate(path(receiverReference));
      checks.add(new DoctorCheck(
          "AS4 receiver certificate", true, "readable X.509 certificate"));
    } catch (Exception ex) {
      checks.add(new DoctorCheck("AS4 receiver certificate", false, diagnostic(ex)));
    }
    return List.copyOf(checks);
  }

  @Override
  public AdapterResult execute(TargetConfig target, AdapterRequest request, AdapterContext context)
      throws AdapterException {
    if (DESCRIBE_ACTION.equals(request.action())) return describeReceiver(target, context);
    if (!"as4.send".equals(request.action())) {
      return AdapterResult.skipped("Unsupported AS4 action: " + request.action());
    }

    String endpointUrl = AdapterSupport.parameter(request.parameters(), "endpointUrl", null);
    String path = AdapterSupport.parameter(request.parameters(), "path", "/as4/accept");
    URI endpoint = endpointUrl == null ? AdapterSupport.resolve(target, path) : URI.create(endpointUrl);
    if (path.contains("mode=error")) return sendControlledFailureProbe(endpoint, request.timeout());

    String messageId = AdapterSupport.parameter(
        request.parameters(), "messageId", UUID.randomUUID() + "@interop-lab");
    InvoiceDelivery invoice;
    try {
      invoice = InvoiceDelivery.from(request.parameters());
    } catch (IOException ex) {
      throw new AdapterException("Cannot build the Peppol business envelope: " + ex.getMessage(), ex, false);
    }
    if (invoice != null && invoice.digestMismatch() != null) return invoice.digestMismatch();
    String sender = partyId(target, request, "sender", "senderPartyId", "POP000001");
    String receiver = partyId(target, request, "receiver", "receiverPartyId", "POP000002");
    String documentType = AdapterSupport.parameter(
        request.parameters(),
        "documentType",
        "urn:oasis:names:specification:ubl:schema:xsd:Invoice-2");
    String process = AdapterSupport.parameter(
        request.parameters(),
        "process",
        "urn:fdc:peppol.eu:2017:poacc:billing:01:1.0");
    String originalSender = AdapterSupport.parameter(
        request.parameters(), "originalSender", "9915:sender");
    String finalRecipient = AdapterSupport.parameter(
        request.parameters(), "finalRecipient", "9915:receiver");
    if (invoice != null) {
      documentType = invoice.routing().documentType();
      process = invoice.processValue();
      originalSender = invoice.participantValue(invoice.routing().sender());
      finalRecipient = invoice.participantValue(invoice.routing().receiver());
    }
    byte[] payload = invoice != null
        ? invoice.envelope()
        : AdapterSupport.parameter(
            request.parameters(),
            "payload",
            "<Invoice xmlns=\"urn:oasis:names:specification:ubl:schema:xsd:Invoice-2\"/>")
            .getBytes(StandardCharsets.UTF_8);

    String keyStoreReference = setting(
        target, context, "senderKeyStore", "fixture:pki-sender");
    String passwordReference = setting(
        target, context, "senderKeyPassword", "fixture:pki-password");
    String trustReference = setting(
        target, context, "trustCertificate", "fixture:pki-ca");
    String receiverCertificateBase64 = AdapterSupport.parameter(
        request.parameters(), "receiverCertificateBase64", null);
    String receiverCertificateReference = receiverCertificateBase64 == null
        ? setting(target, context, "receiverCertificate", "fixture:pki-receiver-cert")
        : null;
    String keyAlias = option(target, "senderKeyAlias", "sender");

    char[] password = AdapterSupport.secret(passwordReference).toCharArray();
    try (Phase4GlobalScope ignored = Phase4GlobalScope.open();
         EphemeralPhase4CryptoFactory cryptoFactory = EphemeralPhase4CryptoFactory.load(
             path(keyStoreReference), keyAlias, password, certificate(path(trustReference)))) {
      X509Certificate receiverCertificate = receiverCertificateBase64 == null
          ? certificate(path(receiverCertificateReference))
          : certificate(Base64.getDecoder().decode(receiverCertificateBase64.replaceAll("\\s+", "")));
      PMode pmode = PeppolPMode.createPeppolPMode(
          sender,
          receiver,
          endpoint.toString(),
          AS4PeppolProfileRegistarSPI.PMODE_ID_PROVIDER,
          false);
      StrictReceiptValidation receiptValidation = new StrictReceiptValidation();
      AtomicReference<Ebms3SignalMessage> signalMessage = new AtomicReference<>();
      AtomicReference<Phase4Exception> sendingException = new AtomicReference<>();
      Instant started = Instant.now();

      EAS4UserMessageSendResult sendResult = AS4Sender.builderUserMessage()
          .as4ProfileID(AS4PeppolProfileRegistarSPI.AS4_PROFILE_ID)
          .httpClientFactory(httpSettings(request.timeout()))
          .httpRetrySettings(new HttpRetrySettings().setMaxRetries(0))
          .pmode(pmode)
          .cryptoFactory(cryptoFactory)
          .receiverCertificate(receiverCertificate)
          .endpointURL(endpoint.toString())
          .messageID(messageId)
          .conversationID(UUID.randomUUID().toString())
          .fromPartyIDType(PeppolPMode.DEFAULT_PARTY_TYPE_ID)
          .fromPartyID(sender)
          .fromRole(CAS4.DEFAULT_INITIATOR_URL)
          .toPartyIDType(PeppolPMode.DEFAULT_PARTY_TYPE_ID)
          .toPartyID(receiver)
          .toRole(CAS4.DEFAULT_RESPONDER_URL)
          .agreementRef(PeppolPMode.DEFAULT_AGREEMENT_ID)
          .service(invoice == null ? PROCESS_SCHEME : invoice.processScheme(), process)
          .action(documentType)
          .addMessageProperty(MessageProperty.builder()
              .name(CAS4.ORIGINAL_SENDER)
              .type(PARTICIPANT_SCHEME)
              .value(originalSender))
          .addMessageProperty(MessageProperty.builder()
              .name(CAS4.FINAL_RECIPIENT)
              .type(PARTICIPANT_SCHEME)
              .value(finalRecipient))
          .payload(AS4OutgoingAttachment.builder()
              .data(payload)
              .mimeTypeXML()
              .compressionGZIP()
              .contentID("payload@interop-lab"))
          .signalMsgConsumer((signal, metadata, state) -> signalMessage.set(signal))
          .signalMsgValidationResultHdl(receiptValidation)
          .sendMessageAndCheckForReceipt(sendingException::set);

      AdapterResult result = result(
          sendResult,
          sendingException.get(),
          receiptValidation,
          signalMessage.get(),
          messageId,
          payload,
          started);
      if (!"SUCCESS".equals(result.outcome())) return result;
      Map<String, String> observed = receiverObservation(target, request.timeout(), messageId);
      AdapterResult withObservation = observed == null ? result : withReceiverObservation(result, observed);
      return invoice == null ? withObservation : invoice.correlate(withObservation, observed);
    } catch (IOException | GeneralSecurityException | RuntimeException ex) {
      throw new AdapterException("AS4 cryptographic exchange failed: " + ex.getMessage(), ex, true);
    } finally {
      Arrays.fill(password, '\0');
    }
  }

  private AdapterResult sendControlledFailureProbe(URI endpoint, Duration timeout)
      throws AdapterException {
    HttpRequest request = HttpRequest.newBuilder(endpoint)
        .timeout(timeout)
        .POST(HttpRequest.BodyPublishers.noBody())
        .build();
    return AdapterSupport.send(client, request);
  }

  /** Returns the receiver's own observation of a message, or null when none is configured. */
  private Map<String, String> receiverObservation(
      TargetConfig target, Duration timeout, String messageId) throws AdapterException {
    String pathTemplate = target.options().get("fixtureEvidencePath");
    if (pathTemplate == null || pathTemplate.isBlank()) return null;

    String encodedMessageId = URLEncoder.encode(messageId, StandardCharsets.UTF_8)
        .replace("+", "%20");
    URI endpoint = AdapterSupport.resolve(
        target, pathTemplate.replace("{messageId}", encodedMessageId));
    HttpRequest request = HttpRequest.newBuilder(endpoint).timeout(timeout).GET().build();
    AdapterResult observation = AdapterSupport.send(client, request);
    if (!"SUCCESS".equals(observation.outcome())) {
      throw new AdapterException(
          "AS4 receiver evidence unavailable for message " + messageId, true);
    }

    Map<String, String> collected = new LinkedHashMap<>();
    observation.body().lines()
        .filter(line -> line.contains("="))
        .map(line -> line.split("=", 2))
        .forEach(parts -> collected.put(parts[0], parts[1]));
    return Collections.unmodifiableMap(collected);
  }

  private static AdapterResult withReceiverObservation(
      AdapterResult result, Map<String, String> observed) {
    List<Evidence> evidence = new ArrayList<>(result.evidence());
    evidence.add(new Evidence(
        "as4.receiver-observation", Instant.now(), new LinkedHashMap<String, Object>(observed)));
    StringBuilder body = new StringBuilder(result.body()).append("; receiver-observed");
    observed.forEach((name, value) -> body.append(' ').append(name).append('=').append(value));
    return new AdapterResult(
        result.outcome(),
        result.statusCode(),
        body.toString(),
        result.headers(),
        result.duration(),
        evidence,
        result.outputs());
  }

  private static HttpClientSettings httpSettings(Duration duration) {
    Timeout timeout = Timeout.ofMilliseconds(Math.max(1L, duration.toMillis()));
    return new HttpClientSettings()
        .setConnectionRequestTimeout(timeout)
        .setConnectTimeout(timeout)
        .setResponseTimeout(timeout);
  }

  private static AdapterResult result(
      EAS4UserMessageSendResult sendResult,
      Phase4Exception sendingException,
      StrictReceiptValidation validation,
      Ebms3SignalMessage signal,
      String messageId,
      byte[] payload,
      Instant started) {
    Duration duration = Duration.between(started, Instant.now());
    if (sendResult.isSuccess() && signal != null) {
      String refToMessageId = signal.getMessageInfo().getRefToMessageId();
      if (!messageId.equals(refToMessageId)) {
        validation.onError("Receipt RefToMessageId does not match the transmitted MessageId");
      }
      if (validation.isValid()) {
        String receiptId = signal.getMessageInfo().getMessageId();
        return new AdapterResult(
            "SUCCESS",
            200,
            "SignalMessage Receipt cryptographically-verified messageId=" + receiptId
                + " refToMessageId=" + refToMessageId,
            Map.of(),
            duration,
            List.of(new Evidence("as4.exchange", Instant.now(), Map.of(
                "messageId", messageId,
                "receiptMessageId", receiptId,
                "refToMessageId", refToMessageId,
                "profile", "peppol-as4-2.0.3",
                "signed", true,
                "encrypted", true,
                "receiptReferencesVerified", true))),
            Map.of(
                "messageId", messageId,
                "receiptMessageId", receiptId,
                "payloadSha256", sha256(payload)));
      }
    }

    List<String> ebmsErrors = signalErrors(signal);
    List<String> failures = new ArrayList<>(ebmsErrors);
    failures.addAll(validation.errors());
    if (sendingException != null) failures.add(describe(sendingException));
    if (failures.isEmpty()) failures.add("phase4 result: " + sendResult.getID());
    if (isTimeout(sendingException)) {
      return new AdapterResult(
          "TIMEOUT",
          null,
          String.join("; ", failures),
          Map.of(),
          duration,
          List.of(new Evidence("as4.timeout", Instant.now(), Map.of(
              "messageId", messageId,
              "phase4Result", sendResult.getID()))));
    }
    return new AdapterResult(
        "AS4_ERROR",
        null,
        String.join("; ", failures),
        Map.of(),
        duration,
        List.of(new Evidence("as4.exchange", Instant.now(), Map.of(
            "messageId", messageId,
            "phase4Result", sendResult.getID(),
            "ebmsErrors", ebmsErrors,
            "receiptReferencesVerified", false))));
  }

  /**
   * Describes the receiving Access Point of this target, meaning its AS4 endpoint and public
   * certificate, so a scenario can publish them in an SMP and then discover them through it. Only
   * public values are returned.
   */
  private static AdapterResult describeReceiver(TargetConfig target, AdapterContext context)
      throws AdapterException {
    String endpointPath = target.options().get("endpointPath");
    URI endpoint = endpointPath == null ? target.baseUrl() : AdapterSupport.resolve(target, endpointPath);
    String reference = setting(target, context, "receiverCertificate", "fixture:pki-receiver-cert");
    try {
      X509Certificate receiver = certificate(path(reference));
      byte[] encoded = receiver.getEncoded();
      String fingerprint = sha256(encoded);
      return new AdapterResult(
          "SUCCESS",
          null,
          "Receiving AP " + endpoint + " certificate sha256=" + fingerprint,
          Map.of(),
          Duration.ZERO,
          List.of(new Evidence("as4.receiver", Instant.now(), Map.of(
              "endpointUrl", endpoint.toString(),
              "receiverCertificateSha256", fingerprint,
              "receiverCertificateSubject", receiver.getSubjectX500Principal().getName()))),
          Map.of(
              "endpointUrl", endpoint.toString(),
              "transportProfile", "peppol-transport-as4-v2_0",
              "receiverCertificateBase64", Base64.getEncoder().encodeToString(encoded),
              "receiverCertificateSha256", fingerprint));
    } catch (IOException | GeneralSecurityException ex) {
      throw new AdapterException("Cannot read the receiver certificate: " + diagnostic(ex), ex, true);
    }
  }

  private static X509Certificate certificate(byte[] encoded)
      throws GeneralSecurityException {
    try (InputStream input = new java.io.ByteArrayInputStream(encoded)) {
      return (X509Certificate) CertificateFactory.getInstance("X.509")
          .generateCertificate(input);
    } catch (IOException ex) {
      throw new GeneralSecurityException("Unable to read receiver certificate", ex);
    }
  }

  private static String sha256(byte[] value) {
    return PeppolBusinessEnvelope.sha256(value);
  }

  private static List<String> signalErrors(Ebms3SignalMessage signal) {
    if (signal == null) return List.of();
    return signal.getError().stream().map(DirectAs4Adapter::describe).toList();
  }

  private static String describe(Ebms3Error error) {
    List<String> details = new ArrayList<>();
    if (error.getErrorCode() != null) details.add(error.getErrorCode());
    if (error.getShortDescription() != null) details.add(error.getShortDescription());
    if (error.getDescriptionValue() != null) details.add(error.getDescriptionValue());
    if (error.getErrorDetail() != null) details.add(error.getErrorDetail());
    return details.isEmpty() ? "Unspecified ebMS error" : String.join(": ", details);
  }

  /**
   * AS4 party IDs (the APs' Peppol seat IDs): a step parameter wins, then the target option, so a
   * real identity's seat ID never has to be written into a scenario.
   */
  private static String partyId(TargetConfig target, AdapterRequest request, String parameter,
      String option, String fallback) throws AdapterException {
    String value = AdapterSupport.parameter(request.parameters(), parameter, null);
    return value != null ? value : option(target, option, fallback);
  }

  /** A plain target option that may also be an {@code env:} or {@code file:} reference. */
  private static String option(TargetConfig target, String name, String fallback)
      throws AdapterException {
    String configured = target.options().get(name);
    if (configured == null) return fallback;
    return configured.startsWith("env:") || configured.startsWith("file:")
        ? AdapterSupport.secret(configured).strip()
        : configured;
  }

  private static String setting(
      TargetConfig target, AdapterContext context, String optionName, String fixtureName)
      throws AdapterException {
    String reference = target.options().getOrDefault(optionName, fixtureName);
    String value = context.runtimeValues().getOrDefault(reference, reference);
    if (reference.startsWith("fixture:") && reference.equals(value)) {
      throw new AdapterException("AS4 fixture value is unavailable: " + reference, true);
    }
    if (value == null || value.isBlank()) {
      throw new AdapterException("Missing direct AS4 setting '" + optionName + "'", true);
    }
    return value;
  }

  private static Path path(String reference) throws AdapterException {
    try {
      return reference.startsWith("file:") ? Path.of(URI.create(reference)) : Path.of(reference);
    } catch (RuntimeException ex) {
      throw new AdapterException("Invalid AS4 file reference", ex, true);
    }
  }

  private static X509Certificate certificate(Path path)
      throws IOException, GeneralSecurityException {
    try (InputStream input = java.nio.file.Files.newInputStream(path)) {
      return (X509Certificate) CertificateFactory.getInstance("X.509")
          .generateCertificate(input);
    }
  }

  private static String diagnostic(Exception ex) {
    return ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
  }

  private static String describe(Throwable throwable) {
    List<String> messages = new ArrayList<>();
    Throwable current = throwable;
    while (current != null && messages.size() < 6) {
      String message = current.getMessage();
      messages.add(current.getClass().getSimpleName()
          + (message == null || message.isBlank() ? "" : ": " + message));
      current = current.getCause();
    }
    return String.join(" -> ", messages);
  }

  private static boolean isTimeout(Throwable throwable) {
    Throwable current = throwable;
    while (current != null) {
      String type = current.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT);
      String message = current.getMessage();
      if (type.contains("timeout")
          || message != null && message.toLowerCase(java.util.Locale.ROOT).contains("timed out")) {
        return true;
      }
      current = current.getCause();
    }
    return false;
  }

  private static final class StrictReceiptValidation
      implements IAS4SignalMessageValidationResultHandler {
    private final List<String> errors = new ArrayList<>();
    private boolean referencesVerified;

    @Override
    public void onSuccess() {
      referencesVerified = true;
    }

    @Override
    public void onError(String errorMessage) {
      errors.add(errorMessage);
    }

    @Override
    public void onNotApplicable() {
      errors.add("Receipt did not contain verifiable signature references");
    }

    private boolean isValid() {
      return referencesVerified && errors.isEmpty();
    }

    private List<String> errors() {
      return List.copyOf(errors);
    }
  }
}
