package io.github.vinitthummar.peppollab.validation;

import io.github.vinitthummar.peppollab.validation.BillingProfile.DeliveryProof;
import io.github.vinitthummar.peppollab.validation.BillingProfile.DocumentKind;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;

/**
 * Registry of billing profiles that the laboratory can validate. Each entry pins one official
 * rule release; adding a release is an explicit, reviewable change.
 */
public final class BillingProfiles {
  public static final String UBL_INVOICE_NAMESPACE =
      "urn:oasis:names:specification:ubl:schema:xsd:Invoice-2";
  public static final String BUSDOX_DOCID_QNS = "busdox-docid-qns";
  public static final String PEPPOL_DOCTYPE_WILDCARD = "peppol-doctype-wildcard";
  public static final String CENBII_PROCID_UBL = "cenbii-procid-ubl";

  private static final Properties VERSIONS = loadVersions();
  private static final Map<String, BillingProfile> PROFILES = register(List.of(
      new BillingProfile(
          "peppol-bis-billing-3",
          "2026.5",
          "Peppol BIS Billing 3.0",
          "3.0.21",
          "https://docs.peppol.eu/poacc/billing/3.0/",
          List.of(),
          "urn:cen.eu:en16931:2017#compliant#urn:fdc:peppol.eu:2017:poacc:billing:3.0",
          CENBII_PROCID_UBL,
          "urn:fdc:peppol.eu:2017:poacc:billing:01:1.0",
          BUSDOX_DOCID_QNS,
          Map.of("Invoice", new DocumentKind(
              UBL_INVOICE_NAMESPACE, "Invoice", "eu.peppol.bis3:invoice:2026.5")),
          ruleArtifact("phive-rules-peppol"),
          LocalDate.of(2026, 8, 17),
          DeliveryProof.LOCAL_ROUTE),
      new BillingProfile(
          "peppol-pint-sg-billing",
          "1.4.1",
          "Peppol PINT Singapore Billing (PINT SG)",
          "1.4.1",
          "https://docs.peppol.eu/poac/sg/pint-sg/",
          List.of("SG"),
          "urn:peppol:pint:billing-1@sg-1",
          CENBII_PROCID_UBL,
          "urn:peppol:bis:billing",
          PEPPOL_DOCTYPE_WILDCARD,
          Map.of("Invoice", new DocumentKind(
              UBL_INVOICE_NAMESPACE, "Invoice", "org.peppol.pint.sg:invoice:1.4.1")),
          ruleArtifact("phive-rules-peppol-pint"),
          LocalDate.of(2026, 5, 25),
          DeliveryProof.VALIDATION_ONLY)));

  private BillingProfiles() {}

  /** Returns every registered profile release in a stable order. */
  public static List<BillingProfile> all() {
    return PROFILES.values().stream()
        .sorted(Comparator.comparing(BillingProfile::id).thenComparing(BillingProfile::release))
        .toList();
  }

  public static Optional<BillingProfile> find(String id, String release) {
    if (id == null || release == null) return Optional.empty();
    return Optional.ofNullable(PROFILES.get(id + "@" + release));
  }

  /**
   * Resolves an explicit profile selection.
   *
   * @throws UnknownProfileException when the profile or release is not registered
   */
  public static BillingProfile require(String id, String release) throws UnknownProfileException {
    if (id == null || id.isBlank()) {
      throw new UnknownProfileException("Document validation requires an explicit 'profile'");
    }
    if (release == null || release.isBlank()) {
      throw new UnknownProfileException(
          "Document validation requires an explicit 'release' for profile '" + id + "'");
    }
    return find(id, release).orElseThrow(() -> new UnknownProfileException(
        "Unknown billing profile '" + id + "' release '" + release + "'. Registered: "
            + all().stream().map(BillingProfile::key).toList()));
  }

  /** Profiles that declare the given jurisdiction; a jurisdiction may have several. */
  public static List<BillingProfile> forJurisdiction(String countryCode) {
    String normalized = countryCode == null ? "" : countryCode.toUpperCase(Locale.ROOT);
    return all().stream().filter(p -> p.jurisdictions().contains(normalized)).toList();
  }

  /** Version of a pinned library recorded in evidence, e.g. {@code phive-rules}. */
  public static String libraryVersion(String name) {
    return VERSIONS.getProperty(name + ".version", "unknown");
  }

  private static String ruleArtifact(String artifactId) {
    return "com.helger.phive.rules:" + artifactId + ":" + libraryVersion("phive-rules");
  }

  private static Map<String, BillingProfile> register(List<BillingProfile> profiles) {
    Map<String, BillingProfile> byKey = new LinkedHashMap<>();
    for (BillingProfile profile : profiles) {
      if (byKey.putIfAbsent(profile.key(), profile) != null) {
        throw new IllegalStateException("Duplicate billing profile " + profile.key());
      }
    }
    return Map.copyOf(byKey);
  }

  private static Properties loadVersions() {
    Properties properties = new Properties();
    try (InputStream in = BillingProfiles.class.getResourceAsStream(
        "/peppol-lab/validation-versions.properties")) {
      if (in != null) properties.load(in);
    } catch (IOException ex) {
      throw new UncheckedIOException(ex);
    }
    return properties;
  }

  /** The selected profile or release is not registered. */
  public static final class UnknownProfileException extends Exception {
    public UnknownProfileException(String message) {
      super(message);
    }
  }
}
