package io.github.vinitthummar.peppollab.validation;

import io.github.vinitthummar.peppollab.api.AdapterContext;
import io.github.vinitthummar.peppollab.api.AdapterException;
import io.github.vinitthummar.peppollab.api.AdapterRequest;
import io.github.vinitthummar.peppollab.api.AdapterResult;
import io.github.vinitthummar.peppollab.api.Capability;
import io.github.vinitthummar.peppollab.api.DoctorCheck;
import io.github.vinitthummar.peppollab.api.Evidence;
import io.github.vinitthummar.peppollab.api.TargetAdapter;
import io.github.vinitthummar.peppollab.api.TargetConfig;
import io.github.vinitthummar.peppollab.validation.BillingProfile.DocumentKind;
import io.github.vinitthummar.peppollab.validation.BillingProfiles.UnknownProfileException;
import io.github.vinitthummar.peppollab.validation.DocumentFacts.NotWellFormedException;
import io.github.vinitthummar.peppollab.validation.PhiveDocumentValidator.RulesetUnavailableException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Validates a business document against one explicitly selected billing profile release.
 *
 * <p>Outcomes: {@code SUCCESS} (the pinned rules accept the document), {@code INVALID} (one or more
 * rules fail), and {@code PROFILE_MISMATCH} (the document's identifiers do not belong to the
 * selected profile, so no rules are run). An unknown profile or an unavailable rule set is a
 * laboratory error, never a document verdict.
 *
 * <p>On success the routing identifiers derived from the profile and the document are exported
 * for later steps. The validated bytes are exported only as a runtime value that reports withhold.
 */
public final class DocumentValidationAdapter implements TargetAdapter {
  public static final String ID = "document-validation";
  public static final String ACTION = "document.validate";
  private static final int MAX_LISTED_VIOLATIONS = 10;
  private static final int MAX_EVIDENCE_VIOLATIONS = 50;

  @Override
  public String id() {
    return ID;
  }

  @Override
  public Set<Capability> capabilities(TargetConfig target) {
    return Set.of(Capability.DOCUMENT_VALIDATION, Capability.EVIDENCE);
  }

  @Override
  public List<DoctorCheck> doctor(TargetConfig target, AdapterContext context) {
    List<DoctorCheck> checks = new ArrayList<>();
    for (BillingProfile profile : BillingProfiles.all()) {
      for (DocumentKind kind : profile.documentKinds().values()) {
        String name = PhiveDocumentValidator.rulesetName(kind.rulesetId());
        checks.add(new DoctorCheck(
            "Billing profile " + profile.key() + " " + kind.rootLocalName(),
            name != null,
            name != null
                ? kind.rulesetId() + " (" + name + ") from " + profile.ruleArtifact()
                : "rule set " + kind.rulesetId() + " is not available in this build"));
      }
    }
    return List.copyOf(checks);
  }

  @Override
  public AdapterResult execute(TargetConfig target, AdapterRequest request, AdapterContext context)
      throws AdapterException {
    if (!ACTION.equals(request.action())) {
      return AdapterResult.skipped("Unsupported document validation action: " + request.action());
    }
    Instant started = Instant.now();
    BillingProfile profile;
    try {
      profile = BillingProfiles.require(
          string(request.parameters(), "profile"), string(request.parameters(), "release"));
    } catch (UnknownProfileException ex) {
      throw new AdapterException(ex.getMessage(), true);
    }
    byte[] document = DocumentSources.load(string(request.parameters(), "document"));
    String documentSha256 = sha256(document);

    DocumentFacts facts;
    try {
      facts = DocumentFacts.read(document);
    } catch (NotWellFormedException ex) {
      return verdict("INVALID", profile, null, null, documentSha256, started,
          List.of(new RuleViolation("LAB-XML-WELL-FORMED", "ERROR", ex.location(),
              "laboratory secure XML parser")),
          List.of(), Map.of());
    }

    DocumentKind kind = profile.documentKind(facts.rootLocalName())
        .filter(k -> k.rootNamespace().equals(facts.rootNamespace()))
        .orElse(null);
    List<RuleViolation> mismatches = profileMismatches(profile, kind, facts);
    if (!mismatches.isEmpty()) {
      return verdict("PROFILE_MISMATCH", profile, kind, null, documentSha256, started,
          mismatches, List.of(), Map.of());
    }

    PhiveDocumentValidator.Result result;
    try {
      result = PhiveDocumentValidator.validate(document, kind.rulesetId());
    } catch (RulesetUnavailableException ex) {
      throw new AdapterException(ex.getMessage(), true);
    }

    Map<String, String> routing = new LinkedHashMap<>();
    if (result.valid()) {
      if (facts.receiverEndpoint() != null) {
        routing.put("receiverParticipantScheme", facts.receiverEndpoint().scheme());
        routing.put("receiverParticipantValue", facts.receiverEndpoint().value());
        routing.put("receiverParticipantIdentifier",
            facts.receiverEndpoint().scheme() + "::" + facts.receiverEndpoint().value());
      }
      if (facts.senderEndpoint() != null) {
        routing.put("senderParticipantScheme", facts.senderEndpoint().scheme());
        routing.put("senderParticipantValue", facts.senderEndpoint().value());
        routing.put("senderParticipantIdentifier",
            facts.senderEndpoint().scheme() + "::" + facts.senderEndpoint().value());
      }
      if (facts.sellerCountry() != null) routing.put("countryC1", facts.sellerCountry());
      routing.put("businessDocumentBase64", Base64.getEncoder().encodeToString(document));
    }
    return verdict(result.valid() ? "SUCCESS" : "INVALID", profile, kind, result, documentSha256,
        started, result.errors(), result.warnings(), routing);
  }

  private static List<RuleViolation> profileMismatches(
      BillingProfile profile, DocumentKind kind, DocumentFacts facts) {
    List<RuleViolation> violations = new ArrayList<>();
    String source = "laboratory profile selection " + profile.key();
    if (kind == null) {
      violations.add(new RuleViolation(
          "LAB-PROFILE-DOCUMENT-KIND", "ERROR",
          "root element {" + facts.rootNamespace() + "}" + facts.rootLocalName()
              + " is not registered; expected one of " + profile.documentKinds().keySet(),
          source));
    }
    if (!Objects.equals(profile.customizationId(), facts.customizationId())) {
      violations.add(new RuleViolation(
          "LAB-PROFILE-CUSTOMIZATION-ID", "ERROR",
          "cbc:CustomizationID is '" + facts.customizationId() + "'; expected '"
              + profile.customizationId() + "'",
          source));
    }
    if (!Objects.equals(profile.processId(), facts.profileId())) {
      violations.add(new RuleViolation(
          "LAB-PROFILE-PROCESS-ID", "ERROR",
          "cbc:ProfileID is '" + facts.profileId() + "'; expected '" + profile.processId() + "'",
          source));
    }
    return violations;
  }

  private static AdapterResult verdict(
      String outcome,
      BillingProfile profile,
      DocumentKind kind,
      PhiveDocumentValidator.Result result,
      String documentSha256,
      Instant started,
      List<RuleViolation> errors,
      List<RuleViolation> warnings,
      Map<String, String> routing) {
    Map<String, String> outputs = new LinkedHashMap<>();
    outputs.put("profile", profile.id());
    outputs.put("release", profile.release());
    outputs.put("profileKey", profile.key());
    outputs.put("deliveryProof", profile.deliveryProof().name());
    outputs.put("documentSha256", documentSha256);
    if (kind != null) {
      outputs.put("rulesetId", kind.rulesetId());
      outputs.put("documentKind", kind.rootLocalName());
    }
    if ("SUCCESS".equals(outcome) && kind != null) {
      String documentType = profile.documentTypeValue(kind);
      outputs.put("documentTypeScheme", profile.documentTypeScheme());
      outputs.put("documentTypeValue", documentType);
      outputs.put("documentTypeIdentifier", profile.documentTypeScheme() + "::" + documentType);
      outputs.put("processScheme", profile.processScheme());
      outputs.put("processValue", profile.processId());
      outputs.put("processIdentifier", profile.processScheme() + "::" + profile.processId());
      outputs.putAll(routing);
    }

    Map<String, Object> attributes = new LinkedHashMap<>();
    attributes.put("verdict", outcome);
    attributes.put("profile", profile.id());
    attributes.put("release", profile.release());
    attributes.put("profileTitle", profile.title());
    attributes.put("specificationVersion", profile.specificationVersion());
    attributes.put("specificationUrl", profile.specificationUrl());
    attributes.put("effectiveFrom", profile.effectiveFrom().toString());
    attributes.put("deliveryProof", profile.deliveryProof().name());
    attributes.put("ruleArtifact", profile.ruleArtifact());
    attributes.put("phiveVersion", BillingProfiles.libraryVersion("phive"));
    if (kind != null) attributes.put("rulesetId", kind.rulesetId());
    if (result != null) {
      attributes.put("rulesetName", result.rulesetName());
      attributes.put("artefacts", result.artefacts().stream().map(a -> Map.of(
          "path", a.path(), "type", a.type(), "validity", a.validity())).toList());
      attributes.put("validationDurationMs", result.durationMs());
    }
    attributes.put("documentSha256", documentSha256);
    attributes.put("errorCount", errors.size());
    attributes.put("warningCount", warnings.size());
    List<Map<String, Object>> listed = new ArrayList<>();
    errors.stream().limit(MAX_EVIDENCE_VIOLATIONS).map(RuleViolation::asEvidence)
        .forEach(listed::add);
    warnings.stream().limit(Math.max(0, MAX_EVIDENCE_VIOLATIONS - listed.size()))
        .map(RuleViolation::asEvidence).forEach(listed::add);
    attributes.put("violations", listed);

    StringBuilder body = new StringBuilder(outcome)
        .append(" profile=").append(profile.key())
        .append(" ruleset=").append(kind == null ? "none" : kind.rulesetId())
        .append(" errors=").append(errors.size())
        .append(" warnings=").append(warnings.size());
    if (!errors.isEmpty()) {
      body.append(": ").append(errors.stream().limit(MAX_LISTED_VIOLATIONS)
          .map(RuleViolation::summary).collect(Collectors.joining("; ")));
      if (errors.size() > MAX_LISTED_VIOLATIONS) {
        body.append("; and ").append(errors.size() - MAX_LISTED_VIOLATIONS).append(" more");
      }
    }
    return new AdapterResult(
        outcome,
        null,
        body.toString(),
        Map.of(),
        Duration.between(started, Instant.now()),
        List.of(new Evidence("document.validation", Instant.now(), attributes)),
        outputs);
  }

  private static String string(Map<String, Object> parameters, String name) {
    Object value = parameters.get(name);
    return value == null ? null : String.valueOf(value);
  }

  static String sha256(byte[] value) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 is unavailable", ex);
    }
  }
}
