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
  public static final String UBL_CREDIT_NOTE_NAMESPACE =
      "urn:oasis:names:specification:ubl:schema:xsd:CreditNote-2";
  public static final String BUSDOX_DOCID_QNS = "busdox-docid-qns";
  public static final String PEPPOL_DOCTYPE_WILDCARD = "peppol-doctype-wildcard";
  public static final String CENBII_PROCID_UBL = "cenbii-procid-ubl";

  private static final Properties VERSIONS = loadVersions();
  private static final Map<String, BillingProfile> PROFILES = register(List.of(
      // Both releases keep the BIS 3 customization and process identifiers; only the rules differ.
      // 2026.5 is in force from 2026-08-17 and, as pinned, includes the BIS Billing 3.0.22 hotfix
      // that is mandatory from 2026-12-14. 2026.11 (BIS Billing 3.1.0) is mandatory from 2027-02-22.
      bisBilling("2026.5", "3.0.22", LocalDate.of(2026, 8, 17)),
      bisBilling("2026.11", "3.1.0", LocalDate.of(2027, 2, 22)),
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
          Map.of(
              "Invoice", new DocumentKind(
                  UBL_INVOICE_NAMESPACE, "Invoice", "org.peppol.pint.sg:invoice:1.4.1"),
              "CreditNote", new DocumentKind(
                  UBL_CREDIT_NOTE_NAMESPACE, "CreditNote", "org.peppol.pint.sg:creditnote:1.4.1")),
          ruleArtifact("phive-rules-peppol-pint"),
          LocalDate.of(2026, 5, 25),
          DeliveryProof.VALIDATION_ONLY),
      // PINT AE (UAE). Both releases are current in phive-rules; 2026.3 (1.0.3) is deprecated
      // there and is not registered. Dates are the validity dates phive-rules records.
      pintAe("2026.5", "1.0.4", LocalDate.of(2026, 5, 28)),
      pintAe("2026.11", "1.0.5", LocalDate.of(2026, 11, 17)),
      // Further PINT jurisdictions: the current, non-deprecated release of each in phive-rules,
      // with the validity date phive-rules records for it.
      pint("aunz", "Australia and New Zealand (PINT A-NZ)", List.of("AU", "NZ"), "1.1.3",
          "creditnote", LocalDate.of(2026, 5, 21)),
      pint("jp", "Japan (PINT JP)", List.of("JP"), "1.1.3", "credit-note",
          LocalDate.of(2026, 5, 18)),
      pint("my", "Malaysia (PINT MY)", List.of("MY"), "1.3.1", "creditnote",
          LocalDate.of(2026, 6, 5)),
      pint("om", "Oman (PINT OM)", List.of("OM"), "1.0.1", "creditnote",
          LocalDate.of(2026, 7, 17))));

  private BillingProfiles() {}

  /** Returns every registered profile release in a stable order. */
  public static List<BillingProfile> all() {
    return PROFILES.values().stream()
        .sorted(Comparator.comparing(BillingProfile::id).thenComparing(BillingProfile::effectiveFrom))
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

  private static BillingProfile bisBilling(
      String release, String specificationVersion, LocalDate effectiveFrom) {
    return new BillingProfile(
        "peppol-bis-billing-3",
        release,
        "Peppol BIS Billing 3",
        specificationVersion,
        "https://docs.peppol.eu/poacc/billing/3.0/",
        List.of(),
        "urn:cen.eu:en16931:2017#compliant#urn:fdc:peppol.eu:2017:poacc:billing:3.0",
        CENBII_PROCID_UBL,
        "urn:fdc:peppol.eu:2017:poacc:billing:01:1.0",
        BUSDOX_DOCID_QNS,
        Map.of(
            "Invoice", new DocumentKind(
                UBL_INVOICE_NAMESPACE, "Invoice", "eu.peppol.bis3:invoice:" + release),
            "CreditNote", new DocumentKind(
                UBL_CREDIT_NOTE_NAMESPACE, "CreditNote", "eu.peppol.bis3:creditnote:" + release)),
        ruleArtifact("phive-rules-peppol"),
        effectiveFrom,
        DeliveryProof.LOCAL_ROUTE);
  }

  private static BillingProfile pintAe(
      String release, String specificationVersion, LocalDate effectiveFrom) {
    return new BillingProfile(
        "peppol-pint-ae-billing",
        release,
        "Peppol PINT United Arab Emirates Billing (PINT AE)",
        specificationVersion,
        "https://docs.peppol.eu/poac/ae/",
        List.of("AE"),
        "urn:peppol:pint:billing-1@ae-1",
        CENBII_PROCID_UBL,
        "urn:peppol:bis:billing",
        PEPPOL_DOCTYPE_WILDCARD,
        Map.of(
            "Invoice", new DocumentKind(
                UBL_INVOICE_NAMESPACE, "Invoice", "org.peppol.pint.ae:invoice:" + release),
            "CreditNote", new DocumentKind(
                UBL_CREDIT_NOTE_NAMESPACE, "CreditNote", "org.peppol.pint.ae:creditnote:" + release)),
        ruleArtifact("phive-rules-peppol-pint"),
        effectiveFrom,
        DeliveryProof.VALIDATION_ONLY);
  }

  /**
   * A PINT jurisdiction whose release is its specification version, as for PINT SG. The rule sets
   * are {@code org.peppol.pint.<code>:invoice:<version>} and the credit note artefact the
   * jurisdiction uses ({@code creditnote}, or {@code credit-note} for Japan).
   */
  private static BillingProfile pint(String code, String name, List<String> jurisdictions,
      String version, String creditNoteArtifact, LocalDate effectiveFrom) {
    String group = "org.peppol.pint." + code;
    return new BillingProfile(
        "peppol-pint-" + code + "-billing",
        version,
        "Peppol PINT " + name + " Billing",
        version,
        "https://docs.peppol.eu/poac/" + code + "/",
        jurisdictions,
        "urn:peppol:pint:billing-1@" + code + "-1",
        CENBII_PROCID_UBL,
        "urn:peppol:bis:billing",
        PEPPOL_DOCTYPE_WILDCARD,
        Map.of(
            "Invoice", new DocumentKind(
                UBL_INVOICE_NAMESPACE, "Invoice", group + ":invoice:" + version),
            "CreditNote", new DocumentKind(
                UBL_CREDIT_NOTE_NAMESPACE, "CreditNote",
                group + ":" + creditNoteArtifact + ":" + version)),
        ruleArtifact("phive-rules-peppol-pint"),
        effectiveFrom,
        DeliveryProof.VALIDATION_ONLY);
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
