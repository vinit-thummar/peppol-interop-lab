package io.github.vinitthummar.peppollab.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vinitthummar.peppollab.core.BuildVersion;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

class PeppolLabTest {
  @TempDir Path temporary;

  @Test
  void reportsTheEmbeddedBuildVersion() {
    StringWriter output = new StringWriter();
    CommandLine command = new CommandLine(new PeppolLab());
    command.setOut(new PrintWriter(output));

    assertThat(command.execute("--version")).isZero();
    assertThat(output.toString()).isEqualTo("peppol-lab " + BuildVersion.current() + "\n");
  }

  @Test
  void bundledScenariosValidate() {
    assertThat(new CommandLine(new PeppolLab()).execute("validate")).isZero();
  }

  @Test
  void doctorChecksConfiguredTargetsAndFixtureAvailability() throws Exception {
    Path config = temporary.resolve("doctor.yml");
    Files.writeString(config, """
        targets:
          public-smp:
            adapter: standard-smp
            baseUrl: fixture:smp
        """);

    CommandLine command = new CommandLine(new PeppolLab());
    assertThat(command.execute("doctor", "--config", config.toString())).isZero();
    assertThat(command.execute(
        "doctor", "--config", config.toString(), "--no-fixtures")).isEqualTo(3);
  }

  @Test
  void doctorTreatsUnreadableConfigurationAsInvalidInput() {
    assertThat(new CommandLine(new PeppolLab()).execute(
        "doctor", "--config", temporary.resolve("missing.yml").toString())).isEqualTo(2);
  }

  @Test
  void bundledPreflightRunsAndWritesBothReports() throws Exception {
    Path output = temporary.resolve("evidence");
    assertThat(new CommandLine(new PeppolLab()).execute("run", "--output", output.toString())).isZero();
    assertThat(output.resolve("results.json")).isRegularFile();
    assertThat(output.resolve("junit.xml")).isRegularFile();
    assertThat(output.resolve("route-summary.json")).isRegularFile();
    assertThat(output.resolve("route-summary.txt")).isRegularFile();
    assertThat(output.resolve("pki/certificates.json")).isRegularFile();
    assertThat(output.resolve("pki/untrusted/certificates.json")).isRegularFile();
    String results = Files.readString(output.resolve("results.json"));
    assertThat(results)
        .contains(
            "as4-signed-encrypted-success",
            "\"signed\" : true",
            "\"encrypted\" : true",
            "\"receiptReferencesVerified\" : true",
            "as4-untrusted-sender-rejection",
            "\"receiptReferencesVerified\" : false",
            "as4-duplicate-message-id",
            "EBMS:4001",
            "as4-payload-integrity",
            "EBMS:0102",
            "dns-naptr-success",
            "dns-nxdomain",
            "dns-servfail",
            "dns-controlled-timeout",
            "peppol-route-proof",
            "receiverCertificateSha256",
            "payloadSha256",
            "invoice-pint-sg-valid",
            "org.peppol.pint.sg:invoice:1.4.1",
            "invoice-pint-sg-rule-violation",
            "BR-108-GST-SG",
            "invoice-profile-mismatch",
            "LAB-PROFILE-CUSTOMIZATION-ID",
            "invoice-bis-billing-route",
            "eu.peppol.bis3:invoice:2026.5",
            "\"receiverCorrelation\" : \"VERIFIED\"",
            "\"businessAcceptance\" : \"NOT_OBSERVED\"",
            "invoice-bis-billing-rule-violation",
            "BR-CO-15",
            "invoice-bis-billing-receiver-missing-process",
            "CAPABILITY_MISSING",
            "invoice-bis-billing-receiver-missing-document",
            "NOT_RUN: route stopped at 'validate-invoice' (INVALID)")
        .doesNotContain(
            "receiverCertificateBase64", "pki-password", ".p12", "PRIVATE KEY",
            "businessDocumentBase64", "Interop Lab Seller", "<Invoice", "LAB-BIS-0001",
            "StandardBusinessDocument");
    assertThat(Files.readString(output.resolve("route-summary.txt")))
        .contains(
            "PEPPOL ROUTE PROOF",
            "PASSED  peppol-route-proof",
            "discover-smp  [SUCCESS]",
            "retrieve-metadata  [SUCCESS]",
            "deliver-as4  [SUCCESS]",
            "route-dns-nxdomain",
            "observed-failure=discover-smp",
            "route-smp-participant-missing",
            "observed-failure=retrieve-metadata",
            "route-as4-http-failure",
            "observed-failure=deliver-as4",
            "PASSED  invoice-bis-billing-route",
            "contract=PASSED observed=ROUTE_COMPLETED",
            "observations: as4Receipt=RECEIVED",
            "receiverCorrelation=VERIFIED",
            "businessAcceptance=NOT_OBSERVED",
            "contract=PASSED observed=STOPPED stopped-at=validate-invoice stage=validation outcome=INVALID",
            "profile=peppol-bis-billing-3@2026.5 ruleset=eu.peppol.bis3:invoice:2026.5 "
                + "rules=com.helger.phive.rules:phive-rules-peppol:4.7.3",
            "rule BR-CO-15 [ERROR] at ",
            "deliver-invoice  [NOT_RUN]  stage=as4",
            "observations: as4Receipt=NOT_RUN businessAcceptance=NOT_RUN",
            "stopped-at=check-capability stage=smp outcome=CAPABILITY_MISSING")
        .doesNotContain("businessDocumentBase64", "<Invoice", "LAB-BIS-0001");
    assertThat(Files.readString(output.resolve("route-summary.json")))
        .contains(
            "receiverCertificateSha256",
            "receiptMessageId",
            "NXDOMAIN",
            "INVALID_METADATA",
            "HTTP_ERROR")
        .doesNotContain("receiverCertificateBase64", "PRIVATE KEY", "businessDocumentBase64");
    assertThat(Files.readString(output.resolve("junit.xml")))
        .contains(
            "<property name=\"stoppedAtStage\" value=\"validation\"/>",
            "<property name=\"ruleIds\" value=\"BR-CO-15\"/>",
            "<property name=\"rulesetId\" value=\"eu.peppol.bis3:invoice:2026.5\"/>",
            "<property name=\"receiverCorrelation\" value=\"VERIFIED\"/>",
            "<property name=\"businessAcceptance\" value=\"NOT_OBSERVED\"/>",
            "<property name=\"rulesetId\" value=\"org.peppol.pint.sg:invoice:1.4.1\"/>",
            "<property name=\"deliveryProof\" value=\"VALIDATION_ONLY\"/>",
            "<property name=\"ruleIds\" value=\"BR-108-GST-SG\"/>")
        .doesNotContain("businessDocumentBase64", "LAB-BIS-0001");
  }

  @Test
  void unknownBillingProfileIsInvalidInputBeforeAnythingRuns() throws Exception {
    Path scenario = temporary.resolve("unknown-profile.yaml");
    Files.writeString(scenario, """
        apiVersion: peppol-interop-lab/v1alpha1
        kind: Scenario
        metadata: { name: unknown-profile, description: x }
        specifications: { smp: "1.4.0", as4: "2.0.3", sbdh: "2.0.2" }
        requires: [DOCUMENT_VALIDATION]
        steps:
          - id: validate-invoice
            target: document-validator
            action: document.validate
            with: { profile: peppol-pint-xx-billing, release: "9.9", document: bundled:x.xml }
            expect: { outcome: SUCCESS }
        """);
    Path output = temporary.resolve("unknown-profile-evidence");

    assertThat(new CommandLine(new PeppolLab()).execute("validate", scenario.toString()))
        .isEqualTo(2);
    assertThat(new CommandLine(new PeppolLab()).execute(
        "run", "--output", output.toString(), scenario.toString())).isEqualTo(2);
    assertThat(output).doesNotExist();
  }

  @Test
  void initRefusesToOverwriteUserFiles() throws Exception {
    assertThat(new CommandLine(new PeppolLab()).execute("init", "--directory", temporary.toString())).isZero();
    String original = Files.readString(temporary.resolve("peppol-lab.yml"));
    assertThat(new CommandLine(new PeppolLab()).execute("init", "--directory", temporary.toString())).isEqualTo(2);
    assertThat(Files.readString(temporary.resolve("peppol-lab.yml"))).isEqualTo(original);
  }
}
