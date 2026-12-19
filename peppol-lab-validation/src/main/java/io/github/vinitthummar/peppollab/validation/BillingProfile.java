package io.github.vinitthummar.peppollab.validation;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * One explicitly versioned billing profile: the business identifiers it governs and the pinned
 * official rule set that decides whether a document conforms to it.
 *
 * <p>A profile is selected by {@code id} and {@code release}; it is never inferred from the
 * document. The document's CustomizationID and ProfileID are then checked against the selection.
 * A profile may apply to several jurisdictions and a jurisdiction may have several profiles, so
 * {@link #jurisdictions()} is informative only. National conditions inside a profile (for example
 * BIS Billing national rules) are applied by the official rule set itself, not by this registry.
 *
 * @param id stable profile identifier used in scenarios, e.g. {@code peppol-bis-billing-3}
 * @param release rule release selected by scenarios, e.g. {@code 2026.5}
 * @param title human-readable specification title
 * @param specificationVersion version published in the specification, e.g. {@code 3.0.21}
 * @param specificationUrl official specification location
 * @param jurisdictions ISO 3166-1 alpha-2 codes for jurisdiction-specific profiles; empty when the
 *     profile is not specific to one jurisdiction
 * @param customizationId the exact {@code cbc:CustomizationID} the document must carry
 * @param processScheme Peppol process identifier scheme
 * @param processId the exact {@code cbc:ProfileID}, used as the Peppol process identifier
 * @param documentTypeScheme Peppol document type identifier scheme for this profile family
 * @param documentKinds UBL document kinds registered for this release, keyed by root local name
 * @param ruleArtifact Maven artifact that publishes the pinned rule set
 * @param effectiveFrom date from which the release is mandatory on the Peppol network
 * @param deliveryProof how far the laboratory has tested this profile
 */
public record BillingProfile(
    String id,
    String release,
    String title,
    String specificationVersion,
    String specificationUrl,
    List<String> jurisdictions,
    String customizationId,
    String processScheme,
    String processId,
    String documentTypeScheme,
    Map<String, DocumentKind> documentKinds,
    String ruleArtifact,
    LocalDate effectiveFrom,
    DeliveryProof deliveryProof) {
  public static final String UBL_VERSION = "2.1";

  public BillingProfile {
    jurisdictions = List.copyOf(jurisdictions);
    documentKinds = Map.copyOf(documentKinds);
  }

  public String key() {
    return id + "@" + release;
  }

  public Optional<DocumentKind> documentKind(String rootLocalName) {
    return Optional.ofNullable(documentKinds.get(rootLocalName));
  }

  /** Builds the Peppol document type identifier value for a document kind of this profile. */
  public String documentTypeValue(DocumentKind kind) {
    return kind.rootNamespace() + "::" + kind.rootLocalName() + "##" + customizationId + "::"
        + UBL_VERSION;
  }

  /**
   * A UBL document kind and the PHIVE validation executor set (VESID) that validates it.
   *
   * @param rootNamespace UBL root element namespace
   * @param rootLocalName UBL root element local name
   * @param rulesetId PHIVE VESID in {@code group:artifact:version} form
   */
  public record DocumentKind(String rootNamespace, String rootLocalName, String rulesetId) {}

  /** Coverage claim used by the support matrix. */
  public enum DeliveryProof {
    /** Validation, SMP capability lookup, and AS4 delivery are proven against local fixtures. */
    LOCAL_ROUTE,
    /** Only document validation is exercised; no delivery route has been tested yet. */
    VALIDATION_ONLY
  }
}
