package io.github.vinitthummar.peppollab.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vinitthummar.peppollab.api.AdapterContext;
import io.github.vinitthummar.peppollab.api.AdapterException;
import io.github.vinitthummar.peppollab.api.AdapterRequest;
import io.github.vinitthummar.peppollab.api.AdapterResult;
import io.github.vinitthummar.peppollab.api.DoctorCheck;
import io.github.vinitthummar.peppollab.api.Scenario;
import io.github.vinitthummar.peppollab.api.ScenarioMetadata;
import io.github.vinitthummar.peppollab.api.ScenarioStep;
import io.github.vinitthummar.peppollab.api.SpecificationVersions;
import io.github.vinitthummar.peppollab.api.StepExpectation;
import io.github.vinitthummar.peppollab.api.TargetConfig;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DocumentValidationAdapterTest {
  private static final String GLN_RULE = "PEPPOL-COMMON-R040";
  private static final String BIS = "peppol-bis-billing-3";
  private static final String BIS_RELEASE = "2026.5";
  private static final String SG = "peppol-pint-sg-billing";
  private static final String SG_RELEASE = "1.4.1";
  private static final TargetConfig TARGET =
      new TargetConfig(DocumentValidationAdapter.ID, URI.create("embedded:phive"), Map.of());

  private final DocumentValidationAdapter adapter = new DocumentValidationAdapter();
  @TempDir Path temporary;

  @Test
  void validBisInvoiceExportsProfileIdentifiersAndWithholdsNothingButTheRuntimePayload()
      throws Exception {
    AdapterResult result = validate(BIS, BIS_RELEASE, "bundled:bis-billing-invoice-valid.xml");

    assertThat(result.outcome()).isEqualTo("SUCCESS");
    assertThat(result.body())
        .startsWith("SUCCESS profile=peppol-bis-billing-3@2026.5 ruleset=eu.peppol.bis3:invoice:2026.5 errors=0");
    assertThat(result.outputs())
        .containsEntry("documentTypeScheme", "busdox-docid-qns")
        .containsEntry("documentTypeValue",
            "urn:oasis:names:specification:ubl:schema:xsd:Invoice-2::Invoice##"
                + "urn:cen.eu:en16931:2017#compliant#urn:fdc:peppol.eu:2017:poacc:billing:3.0::2.1")
        .containsEntry("processIdentifier",
            "cenbii-procid-ubl::urn:fdc:peppol.eu:2017:poacc:billing:01:1.0")
        .containsEntry("receiverParticipantIdentifier", "iso6523-actorid-upis::0088:0000000000024")
        .containsEntry("senderParticipantValue", "0088:0000000000017")
        .containsEntry("countryC1", "BE")
        .containsEntry("deliveryProof", "LOCAL_ROUTE");
    byte[] original = bundled("bis-billing-invoice-valid.xml");
    assertThat(Base64.getDecoder().decode(result.outputs().get("businessDocumentBase64")))
        .isEqualTo(original);
    assertThat(result.outputs().get("documentSha256"))
        .isEqualTo(DocumentValidationAdapter.sha256(original));

    Map<String, Object> evidence = result.evidence().getFirst().attributes();
    assertThat(evidence)
        .containsEntry("verdict", "SUCCESS")
        .containsEntry("rulesetId", "eu.peppol.bis3:invoice:2026.5")
        .containsEntry("ruleArtifact", "com.helger.phive.rules:phive-rules-peppol:4.7.3")
        .containsEntry("specificationVersion", "3.0.22");
    assertThat(String.valueOf(evidence.get("artefacts")))
        .contains("UBL-Invoice-2.1.xsd", "CEN-EN16931-UBL.xslt", "PEPPOL-EN16931-UBL.xslt");
  }

  @Test
  void ruleViolationReportsStableRuleIdAndLocationWithoutDocumentContent() throws Exception {
    AdapterResult result = validate(BIS, BIS_RELEASE, "bundled:bis-billing-invoice-br-co-15.xml");

    assertThat(result.outcome()).isEqualTo("INVALID");
    assertThat(result.body()).contains("errors=1", "BR-CO-15 at /:Invoice[1]");
    assertThat(result.outputs())
        .containsKeys("profile", "release", "rulesetId", "documentSha256")
        .doesNotContainKeys("businessDocumentBase64", "documentTypeValue",
            "receiverParticipantValue");
    assertThat(String.valueOf(result.evidence().getFirst().attributes().get("violations")))
        .contains("ruleId=BR-CO-15", "location=/:Invoice[1]", "CEN-EN16931-UBL.xslt");
    assertNoDocumentContent(result);
  }

  @Test
  void theSameInvoiceIsJudgedByTheReleaseThatWasSelected() throws Exception {
    String document = "bundled:bis-billing-invoice-gln-12-digits.xml";

    AdapterResult current = validate(BIS, BIS_RELEASE, document);
    AdapterResult next = validate(BIS, "2026.11", document);

    assertThat(current.outcome()).isEqualTo("SUCCESS");
    assertThat(current.outputs()).containsEntry("rulesetId", "eu.peppol.bis3:invoice:2026.5");
    assertThat(next.outcome()).isEqualTo("INVALID");
    assertThat(next.outputs()).containsEntry("rulesetId", "eu.peppol.bis3:invoice:2026.11");
    assertThat(next.body()).contains("errors=1", GLN_RULE + " at ");
    assertThat(next.evidence().getFirst().attributes())
        .containsEntry("specificationVersion", "3.1.0")
        .containsEntry("effectiveFrom", "2027-02-22");
    assertNoDocumentContent(next);
  }

  @Test
  void singaporePintUsesItsOwnPinnedRulesThroughTheSameEntryPoint() throws Exception {
    AdapterResult valid = validate(SG, SG_RELEASE, "bundled:pint-sg-invoice-valid.xml");
    assertThat(valid.outcome()).isEqualTo("SUCCESS");
    assertThat(valid.outputs())
        .containsEntry("rulesetId", "org.peppol.pint.sg:invoice:1.4.1")
        .containsEntry("documentTypeIdentifier",
            "peppol-doctype-wildcard::urn:oasis:names:specification:ubl:schema:xsd:Invoice-2"
                + "::Invoice##urn:peppol:pint:billing-1@sg-1::2.1")
        .containsEntry("processValue", "urn:peppol:bis:billing")
        .containsEntry("deliveryProof", "VALIDATION_ONLY");
    assertThat(String.valueOf(valid.evidence().getFirst().attributes().get("artefacts")))
        .contains("pint-sg/1.4.1", "PINT-jurisdiction-aligned-rules.xslt");

    AdapterResult invalid = validate(SG, SG_RELEASE, "bundled:pint-sg-invoice-missing-uuid.xml");
    assertThat(invalid.outcome()).isEqualTo("INVALID");
    assertThat(invalid.body()).contains("BR-108-GST-SG at /:Invoice[1]/cac:TaxTotal[1]");
    assertNoDocumentContent(invalid);
  }

  @Test
  void documentFromAnotherProfileIsAnExplicitMismatchAndNoRulesRun() throws Exception {
    AdapterResult result = validate(BIS, BIS_RELEASE, "bundled:pint-sg-invoice-valid.xml");

    assertThat(result.outcome()).isEqualTo("PROFILE_MISMATCH");
    assertThat(result.body())
        .contains("LAB-PROFILE-CUSTOMIZATION-ID", "urn:peppol:pint:billing-1@sg-1",
            "LAB-PROFILE-PROCESS-ID", "urn:peppol:bis:billing");
    assertThat(result.evidence().getFirst().attributes()).doesNotContainKey("artefacts");
    assertThat(result.outputs()).doesNotContainKey("businessDocumentBase64");
  }

  @Test
  void unknownProfileOrReleaseIsALaboratoryErrorThatNamesTheRegisteredProfiles() {
    assertThatThrownBy(() -> validate("peppol-pint-xx", "1.0", "bundled:bis-billing-invoice-valid.xml"))
        .isInstanceOf(AdapterException.class)
        .hasMessageContaining("Unknown billing profile 'peppol-pint-xx' release '1.0'")
        .hasMessageContaining("peppol-bis-billing-3@2026.5")
        .satisfies(ex -> assertThat(((AdapterException) ex).isInfrastructureFailure()).isTrue());
    assertThatThrownBy(() -> validate(BIS, "2019.1", "bundled:bis-billing-invoice-valid.xml"))
        .hasMessageContaining("release '2019.1'");
    assertThatThrownBy(() -> validate(BIS, null, "bundled:bis-billing-invoice-valid.xml"))
        .hasMessageContaining("explicit 'release'");
  }

  @Test
  void doctypeAndExternalEntitiesAreRejectedBeforeAnyRuleRuns() throws Exception {
    Path secret = Files.writeString(temporary.resolve("secret.txt"), "TOP-SECRET-VALUE");
    Path hostile = Files.writeString(temporary.resolve("hostile.xml"), """
        <?xml version="1.0"?>
        <!DOCTYPE Invoice [<!ENTITY x SYSTEM "%s">]>
        <Invoice xmlns="urn:oasis:names:specification:ubl:schema:xsd:Invoice-2">&x;</Invoice>
        """.formatted(secret.toUri()));

    AdapterResult result = validate(BIS, BIS_RELEASE, hostile.toString());

    assertThat(result.outcome()).isEqualTo("INVALID");
    assertThat(result.body()).contains("LAB-XML-WELL-FORMED").doesNotContain("TOP-SECRET-VALUE");
  }

  @Test
  void schemaViolationsUseTheValidatorKeyAndLineInsteadOfTheMessage() throws Exception {
    String valid = new String(bundled("bis-billing-invoice-valid.xml"), StandardCharsets.UTF_8);
    Path broken = Files.writeString(temporary.resolve("broken.xml"), valid.replace(
        "<cbc:IssueDate>2026-12-01</cbc:IssueDate>", "<cbc:IssueDate>not-a-date-SENSITIVE</cbc:IssueDate>"));

    AdapterResult result = validate(BIS, BIS_RELEASE, "file:" + broken.toAbsolutePath());

    assertThat(result.outcome()).isEqualTo("INVALID");
    assertThat(result.body()).containsPattern("XSD:cvc-[a-z.0-9-]+ at line \\d+");
    assertThat(result.body() + result.evidence()).doesNotContain("SENSITIVE");
  }

  @Test
  void missingDocumentIsALaboratoryError() {
    assertThatThrownBy(() -> validate(BIS, BIS_RELEASE, "bundled:does-not-exist.xml"))
        .isInstanceOf(AdapterException.class)
        .hasMessageContaining("Bundled document not found");
    assertThatThrownBy(() -> validate(BIS, BIS_RELEASE, "bundled:../secret.xml"))
        .hasMessageContaining("Invalid bundled document name");
  }

  @Test
  void doctorConfirmsEveryRegisteredRuleSetIsLoadable() {
    List<DoctorCheck> checks = adapter.doctor(TARGET, context());
    int kinds = BillingProfiles.all().stream().mapToInt(p -> p.documentKinds().size()).sum();
    assertThat(checks).hasSize(kinds).allMatch(DoctorCheck::successful);
    assertThat(checks).extracting(DoctorCheck::message)
        .anyMatch(m -> m.contains("BIS Billing 3.0.22"))
        .anyMatch(m -> m.contains("BIS Billing 3.1.0"))
        .anyMatch(m -> m.contains("OpenPeppol UBL Credit Note (2026.5)"))
        .anyMatch(m -> m.contains("OpenPeppol UBL Credit Note (2026.11)"))
        .anyMatch(m -> m.contains("Peppol PINT Singapore Invoice (UBL) 1.4.1"))
        .anyMatch(m -> m.contains("Peppol PINT Singapore Credit Note (UBL) 1.4.1"))
        .anyMatch(m -> m.contains("Peppol PINT AE Invoice (UBL) 2026-11 (aka 1.0.5)"))
        .anyMatch(m -> m.contains("Peppol PINT AE Credit Note (UBL) 2026-05 (aka 1.0.4)"));
  }

  @Test
  void uaePintInvoiceAndCreditNotePassBothRegisteredReleasesAndABadTrnIsNamed() throws Exception {
    for (String release : List.of("2026.5", "2026.11")) {
      AdapterResult invoice = validate("peppol-pint-ae-billing", release, "bundled:pint-ae-invoice-valid.xml");
      assertThat(invoice.outcome()).as(release).isEqualTo("SUCCESS");
      assertThat(invoice.outputs())
          .containsEntry("rulesetId", "org.peppol.pint.ae:invoice:" + release)
          .containsEntry("documentTypeScheme", "peppol-doctype-wildcard")
          .containsEntry("processValue", "urn:peppol:bis:billing")
          .containsEntry("receiverParticipantIdentifier", "iso6523-actorid-upis::0235:1000000001")
          .containsEntry("countryC1", "AE");
    }
    AdapterResult creditNote =
        validate("peppol-pint-ae-billing", "2026.11", "bundled:pint-ae-credit-note-valid.xml");
    assertThat(creditNote.outcome()).isEqualTo("SUCCESS");
    assertThat(creditNote.outputs()).containsEntry("rulesetId", "org.peppol.pint.ae:creditnote:2026.11");

    AdapterResult badTrn =
        validate("peppol-pint-ae-billing", "2026.11", "bundled:pint-ae-invoice-invalid-trn.xml");
    assertThat(badTrn.outcome()).isEqualTo("INVALID");
    assertThat(badTrn.body()).contains("ibr-132-ae", "errors=1");
    assertThat(BillingProfiles.forJurisdiction("ae")).extracting(BillingProfile::key)
        .containsExactly("peppol-pint-ae-billing@2026.5", "peppol-pint-ae-billing@2026.11");
  }

  @Test
  void validBisCreditNoteIsRoutedAsACreditNoteDocumentType() throws Exception {
    AdapterResult result = validate(BIS, BIS_RELEASE, "bundled:bis-billing-credit-note-valid.xml");

    assertThat(result.outcome()).isEqualTo("SUCCESS");
    assertThat(result.body()).startsWith(
        "SUCCESS profile=peppol-bis-billing-3@2026.5 ruleset=eu.peppol.bis3:creditnote:2026.5 errors=0");
    assertThat(result.outputs())
        .containsEntry("documentKind", "CreditNote")
        .containsEntry("documentTypeValue",
            "urn:oasis:names:specification:ubl:schema:xsd:CreditNote-2::CreditNote##"
                + "urn:cen.eu:en16931:2017#compliant#urn:fdc:peppol.eu:2017:poacc:billing:3.0::2.1")
        .containsEntry("processIdentifier",
            "cenbii-procid-ubl::urn:fdc:peppol.eu:2017:poacc:billing:01:1.0")
        .containsEntry("receiverParticipantIdentifier", "iso6523-actorid-upis::0088:0000000000048");
    assertThat(String.valueOf(result.evidence().getFirst().attributes().get("artefacts")))
        .contains("UBL-CreditNote-2.1.xsd");
  }

  @Test
  void creditNoteRulesAreTheOfficialOnesForTheSelectedRelease() throws Exception {
    AdapterResult current = validate(BIS, BIS_RELEASE, "bundled:bis-billing-credit-note-br-co-15.xml");
    assertThat(current.outcome()).isEqualTo("INVALID");
    assertThat(current.body()).contains("BR-CO-15");

    AdapterResult next = validate(BIS, "2026.11", "bundled:bis-billing-credit-note-valid.xml");
    assertThat(next.outcome()).isEqualTo("SUCCESS");
    assertThat(next.outputs()).containsEntry("rulesetId", "eu.peppol.bis3:creditnote:2026.11");

    AdapterResult singapore = validate(SG, SG_RELEASE, "bundled:pint-sg-credit-note-valid.xml");
    assertThat(singapore.outcome()).isEqualTo("SUCCESS");
    assertThat(singapore.outputs()).containsEntry("rulesetId", "org.peppol.pint.sg:creditnote:1.4.1");
  }

  @Test
  void profilesAreSelectedExplicitlyAndJurisdictionsMayHaveSeveral() {
    assertThat(BillingProfiles.all()).extracting(BillingProfile::key)
        .containsExactly(
            "peppol-bis-billing-3@2026.5", "peppol-bis-billing-3@2026.11",
            "peppol-pint-ae-billing@2026.5", "peppol-pint-ae-billing@2026.11",
            "peppol-pint-aunz-billing@1.1.3", "peppol-pint-jp-billing@1.1.3",
            "peppol-pint-my-billing@1.3.1", "peppol-pint-om-billing@1.0.1",
            "peppol-pint-sg-billing@1.4.1");
    assertThat(BillingProfiles.forJurisdiction("sg")).extracting(BillingProfile::id)
        .containsExactly("peppol-pint-sg-billing");
    assertThat(BillingProfiles.forJurisdiction("NZ")).extracting(BillingProfile::id)
        .containsExactly("peppol-pint-aunz-billing");
    assertThat(BillingProfiles.find("peppol-pint-jp-billing", "1.1.3").orElseThrow()
        .documentKinds().get("CreditNote").rulesetId())
        .isEqualTo("org.peppol.pint.jp:credit-note:1.1.3");
    assertThat(BillingProfiles.forJurisdiction("BE")).isEmpty();
  }

  @Test
  void scenarioChecksRejectUnknownProfilesBeforeExecution() {
    Scenario scenario = new Scenario(
        Scenario.API_VERSION, "Scenario",
        new ScenarioMetadata("bad-profile", "x", List.of()),
        new SpecificationVersions("1.4.0", "2.0.3", "2.0.2"),
        List.of(),
        List.of(
            new ScenarioStep("validate", "document-validator", DocumentValidationAdapter.ACTION,
                Map.of("profile", "peppol-bis-billing-3", "release", "1999.1",
                    "document", "bundled:x.xml"),
                new StepExpectation(null, "SUCCESS", null, null, null, null)),
            new ScenarioStep("ok", "document-validator", DocumentValidationAdapter.ACTION,
                Map.of("profile", BIS, "release", BIS_RELEASE),
                new StepExpectation(null, "SUCCESS", null, null, null, null))));

    assertThat(DocumentScenarioChecks.violations(List.of(scenario)))
        .containsExactly(
            "bad-profile: step 'validate': Unknown billing profile 'peppol-bis-billing-3' "
                + "release '1999.1'. Registered: [peppol-bis-billing-3@2026.5, "
                + "peppol-bis-billing-3@2026.11, peppol-pint-ae-billing@2026.5, "
                + "peppol-pint-ae-billing@2026.11, peppol-pint-aunz-billing@1.1.3, "
                + "peppol-pint-jp-billing@1.1.3, peppol-pint-my-billing@1.3.1, "
                + "peppol-pint-om-billing@1.0.1, peppol-pint-sg-billing@1.4.1]",
            "bad-profile: step 'ok' must declare 'document'");
  }

  private AdapterResult validate(String profile, String release, String document)
      throws AdapterException {
    java.util.HashMap<String, Object> parameters = new java.util.HashMap<>();
    if (profile != null) parameters.put("profile", profile);
    if (release != null) parameters.put("release", release);
    parameters.put("document", document);
    return adapter.execute(
        TARGET,
        new AdapterRequest(DocumentValidationAdapter.ACTION, parameters, Duration.ofSeconds(60)),
        context());
  }

  private AdapterContext context() {
    return new AdapterContext(temporary, false, Map.of());
  }

  private static byte[] bundled(String name) throws Exception {
    try (InputStream in = DocumentValidationAdapterTest.class.getResourceAsStream(
        DocumentSources.BUNDLED_DIRECTORY + name)) {
      return in.readAllBytes();
    }
  }

  private static void assertNoDocumentContent(AdapterResult result) {
    String everything = result.body() + result.evidence() + result.outputs();
    assertThat(everything).doesNotContain(
        "Interop Lab Seller", "Interop Lab Buyer", "130.00", "Laboratory Street", "<Invoice");
  }
}
