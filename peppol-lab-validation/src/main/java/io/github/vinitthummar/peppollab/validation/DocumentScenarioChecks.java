package io.github.vinitthummar.peppollab.validation;

import io.github.vinitthummar.peppollab.api.Scenario;
import io.github.vinitthummar.peppollab.api.ScenarioStep;
import java.util.ArrayList;
import java.util.List;

/**
 * Static checks for {@code document.validate} steps, run before any scenario executes so that an
 * unknown profile or release is reported as invalid input rather than as a run-time failure.
 */
public final class DocumentScenarioChecks {
  private DocumentScenarioChecks() {}

  public static List<String> violations(List<Scenario> scenarios) {
    List<String> violations = new ArrayList<>();
    for (Scenario scenario : scenarios) {
      for (ScenarioStep step : scenario.steps()) {
        if (!DocumentValidationAdapter.ACTION.equals(step.action())) continue;
        String prefix = scenario.metadata().name() + ": step '" + step.id() + "'";
        Object profile = step.with().get("profile");
        Object release = step.with().get("release");
        Object document = step.with().get("document");
        if (document == null || String.valueOf(document).isBlank()) {
          violations.add(prefix + " must declare 'document'");
        }
        if (isReference(profile) || isReference(release)) continue;
        try {
          BillingProfiles.require(
              profile == null ? null : String.valueOf(profile),
              release == null ? null : String.valueOf(release));
        } catch (BillingProfiles.UnknownProfileException ex) {
          violations.add(prefix + ": " + ex.getMessage());
        }
      }
    }
    return List.copyOf(violations);
  }

  private static boolean isReference(Object value) {
    return value instanceof String string && string.contains("${");
  }
}
