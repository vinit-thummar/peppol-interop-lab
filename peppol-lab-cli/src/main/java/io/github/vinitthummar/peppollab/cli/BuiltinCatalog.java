package io.github.vinitthummar.peppollab.cli;

import io.github.vinitthummar.peppollab.api.Scenario;
import io.github.vinitthummar.peppollab.core.ScenarioLoader;
import io.github.vinitthummar.peppollab.core.ScenarioValidationException;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;

final class BuiltinCatalog {
  static final List<String> RESOURCES = List.of(
      "/scenarios/v0.1/smp-service-group.yaml",
      "/scenarios/v0.1/smp-identifier-encoding.yaml",
      "/scenarios/v0.1/smp-unknown-participant.yaml",
      "/scenarios/v0.1/smp-unknown-document.yaml",
      "/scenarios/v0.1/smp-endpoint-metadata.yaml",
      "/scenarios/v0.1/smp-invalid-metadata.yaml",
      "/scenarios/v0.1/as4-success.yaml",
      "/scenarios/v0.1/as4-routing-identifiers.yaml",
      "/scenarios/v0.1/as4-untrusted-sender.yaml",
      "/scenarios/v0.1/as4-duplicate-message-id.yaml",
      "/scenarios/v0.1/as4-payload-integrity.yaml",
      "/scenarios/v0.1/as4-controlled-error.yaml",
      "/scenarios/v0.1/as4-timeout.yaml",
      "/scenarios/v0.1/smp-timeout.yaml",
      "/scenarios/v0.1/dns-naptr-success.yaml",
      "/scenarios/v0.1/dns-nxdomain.yaml",
      "/scenarios/v0.1/dns-servfail.yaml",
      "/scenarios/v0.1/dns-delay.yaml",
      "/scenarios/v0.1/dns-timeout.yaml",
      "/scenarios/v0.1/peppol-route-proof.yaml",
      "/scenarios/v0.1/route-dns-nxdomain.yaml",
      "/scenarios/v0.1/route-smp-participant-missing.yaml",
      "/scenarios/v0.1/route-smp-invalid-metadata.yaml",
      "/scenarios/v0.1/route-as4-http-failure.yaml",
      "/scenarios/v0.1/invoice-bis-billing-route.yaml",
      "/scenarios/v0.1/invoice-bis-billing-rule-violation.yaml",
      "/scenarios/v0.1/invoice-bis-billing-receiver-missing-process.yaml",
      "/scenarios/v0.1/invoice-bis-billing-receiver-missing-document.yaml",
      "/scenarios/v0.1/invoice-bis-billing-2026-11-route.yaml",
      "/scenarios/v0.1/invoice-bis-billing-release-difference.yaml",
      "/scenarios/v0.1/invoice-pint-sg-valid.yaml",
      "/scenarios/v0.1/invoice-pint-sg-rule-violation.yaml",
      "/scenarios/v0.1/invoice-profile-mismatch.yaml",
      "/scenarios/v0.1/credit-note-bis-billing-route.yaml",
      "/scenarios/v0.1/credit-note-bis-billing-rule-violation.yaml",
      "/scenarios/v0.1/credit-note-bis-billing-receiver-missing-document.yaml",
      "/scenarios/v0.1/credit-note-pint-sg-valid.yaml",
      "/scenarios/v0.1/invoice-pint-ae-valid.yaml",
      "/scenarios/v0.1/credit-note-pint-ae-valid.yaml",
      "/scenarios/v0.1/invoice-pint-ae-invalid-trn.yaml",
      "/scenarios/v0.1/invoice-pint-aunz-valid.yaml",
      "/scenarios/v0.1/credit-note-pint-aunz-valid.yaml",
      "/scenarios/v0.1/invoice-pint-aunz-invalid-abn.yaml",
      "/scenarios/v0.1/invoice-pint-jp-valid.yaml",
      "/scenarios/v0.1/credit-note-pint-jp-valid.yaml",
      "/scenarios/v0.1/invoice-pint-jp-missing-registration-prefix.yaml",
      "/scenarios/v0.1/invoice-pint-my-valid.yaml",
      "/scenarios/v0.1/credit-note-pint-my-valid.yaml",
      "/scenarios/v0.1/invoice-pint-my-generic-tax-category.yaml",
      "/scenarios/v0.1/invoice-pint-om-valid.yaml",
      "/scenarios/v0.1/credit-note-pint-om-valid.yaml",
      "/scenarios/v0.1/invoice-pint-om-invalid-transaction-type.yaml");

  private BuiltinCatalog() {}

  static List<Scenario> load(ScenarioLoader loader) throws IOException, ScenarioValidationException {
    java.util.ArrayList<Scenario> scenarios = new java.util.ArrayList<>();
    for (String resource : RESOURCES) {
      try (InputStream in = BuiltinCatalog.class.getResourceAsStream(resource)) {
        if (in == null) throw new IOException("Missing built-in scenario: " + resource);
        scenarios.add(loader.loadScenario(in, resource));
      }
    }
    return List.copyOf(scenarios);
  }
}
