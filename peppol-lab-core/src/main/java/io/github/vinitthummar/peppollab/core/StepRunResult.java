package io.github.vinitthummar.peppollab.core;

import io.github.vinitthummar.peppollab.api.AdapterResult;
import io.github.vinitthummar.peppollab.api.ScenarioStatus;
import java.util.List;

/**
 * Result of one scenario step. {@code action} is the requested adapter action (for example
 * {@code smp.get}); it is null for synthetic steps such as target cleanup.
 */
public record StepRunResult(
    String id,
    ScenarioStatus status,
    String message,
    AdapterResult adapterResult,
    List<String> failures,
    String action) {
  public StepRunResult {
    failures = failures == null ? List.of() : List.copyOf(failures);
  }

  public StepRunResult(
      String id, ScenarioStatus status, String message, AdapterResult adapterResult,
      List<String> failures) {
    this(id, status, message, adapterResult, failures, null);
  }
}
