package io.github.vinitthummar.peppollab.core;

import io.github.vinitthummar.peppollab.api.*;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class ScenarioEngine {
  /** Scenarios with this tag are delivery routes: an observed stop ends the route. */
  public static final String ROUTE_TAG = "route-proof";
  /** Marker for route steps that were deliberately not executed. */
  public static final String NOT_RUN = "NOT_RUN";
  private static final String SUCCESS = "SUCCESS";
  private final LabConfig config;
  private final AdapterRegistry adapters;
  private final AdapterContext context;

  public ScenarioEngine(LabConfig config, AdapterRegistry adapters, AdapterContext context) {
    this.config = config;
    this.adapters = adapters;
    this.context = context;
  }

  public RunReport run(List<Scenario> scenarios) {
    Instant started = Instant.now();
    List<ScenarioRunResult> results = scenarios.stream().map(this::runOne).toList();
    return new RunReport(BuildVersion.current(), started, Instant.now(), results);
  }

  private ScenarioRunResult runOne(Scenario scenario) {
    Instant started = Instant.now();
    Set<Capability> available = new HashSet<>();
    try {
      for (ScenarioStep step : scenario.steps()) {
        TargetConfig target = requireTarget(step.target());
        ProductionGuard.check(resolve(target.baseUrl()), context.allowProduction());
        available.addAll(adapters.require(target.adapter()).capabilities(target));
      }
    } catch (RuntimeException ex) {
      return result(scenario, ScenarioStatus.ERROR, ex.getMessage(), started, List.of());
    }

    List<Capability> missing = scenario.requires().stream().filter(c -> !available.contains(c)).toList();
    if (!missing.isEmpty()) {
      return result(scenario, ScenarioStatus.SKIPPED, "Missing capabilities: " + missing, started, List.of());
    }

    List<StepRunResult> steps = new ArrayList<>();
    Map<String, Map<String, String>> outputsByStep = new LinkedHashMap<>();
    ScenarioStatus scenarioStatus = ScenarioStatus.PASSED;
    String message = "All expectations passed";
    boolean route = scenario.metadata().tags().contains(ROUTE_TAG);
    for (int index = 0; index < scenario.steps().size(); index++) {
      ScenarioStep step = scenario.steps().get(index);
      TargetConfig target = requireTarget(step.target());
      TargetAdapter adapter = adapters.require(target.adapter());
      try {
        Map<String, Object> parameters = StepOutputReferences.resolve(step.with(), outputsByStep);
        guardDynamicUris(parameters);
        long timeoutMs = number(parameters.get("timeoutMs"), 10_000L);
        AdapterResult actual = adapter.execute(
            target, new AdapterRequest(step.action(), parameters, Duration.ofMillis(timeoutMs)), context);
        if ("SKIPPED".equalsIgnoreCase(actual.outcome())) {
          steps.add(new StepRunResult(
              step.id(), ScenarioStatus.SKIPPED, actual.body(), reportSafe(actual), List.of(),
              step.action()));
          scenarioStatus = ScenarioStatus.SKIPPED;
          message = actual.body();
          break;
        }
        List<String> failures = assertResult(step.expect(), actual);
        ScenarioStatus status = failures.isEmpty() ? ScenarioStatus.PASSED : ScenarioStatus.FAILED;
        steps.add(new StepRunResult(
            step.id(), status,
            failures.isEmpty() ? "Expectations passed" : String.join("; ", failures),
            reportSafe(actual), failures, step.action()));
        if (!failures.isEmpty()) {
          scenarioStatus = ScenarioStatus.FAILED;
          message = "Step '" + step.id() + "' failed: " + String.join("; ", failures);
          break;
        }
        outputsByStep.put(step.id(), actual.outputs());
        if (route && !SUCCESS.equalsIgnoreCase(actual.outcome())) {
          // The expected stop was observed. Later hops are recorded, never executed, so the
          // evidence proves that delivery did not continue past the failing stage.
          for (ScenarioStep remaining : scenario.steps().subList(index + 1, scenario.steps().size())) {
            steps.add(new StepRunResult(
                remaining.id(),
                ScenarioStatus.SKIPPED,
                NOT_RUN + ": route stopped at '" + step.id() + "' (" + actual.outcome() + ")",
                null,
                List.of(),
                remaining.action()));
          }
          break;
        }
      } catch (AdapterException ex) {
        ScenarioStatus status = ex.isInfrastructureFailure() ? ScenarioStatus.ERROR : ScenarioStatus.FAILED;
        steps.add(new StepRunResult(
            step.id(), status, ex.getMessage(), null, List.of(ex.getMessage()), step.action()));
        scenarioStatus = status;
        message = ex.getMessage();
        break;
      } catch (IllegalArgumentException ex) {
        steps.add(new StepRunResult(
            step.id(), ScenarioStatus.ERROR, ex.getMessage(), null, List.of(ex.getMessage()),
            step.action()));
        scenarioStatus = ScenarioStatus.ERROR;
        message = ex.getMessage();
        break;
      }
    }
    for (String targetName : scenario.steps().stream()
        .map(ScenarioStep::target)
        .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new))) {
      TargetConfig target = requireTarget(targetName);
      try {
        adapters.require(target.adapter()).cleanup(target, context);
      } catch (AdapterException ex) {
        String cleanupMessage = "Cleanup failed for target '" + targetName + "': " + ex.getMessage();
        steps.add(new StepRunResult(
            "cleanup:" + targetName,
            ScenarioStatus.ERROR,
            cleanupMessage,
            null,
            List.of(cleanupMessage)));
        scenarioStatus = ScenarioStatus.ERROR;
        message = cleanupMessage;
      }
    }
    return result(scenario, scenarioStatus, message, started, steps);
  }

  private List<String> assertResult(StepExpectation expected, AdapterResult actual) {
    List<String> failures = new ArrayList<>();
    if (expected.status() != null && !expected.status().equals(actual.statusCode())) {
      failures.add("expected status " + expected.status() + " but was " + actual.statusCode());
    }
    if (expected.outcome() != null && !expected.outcome().equalsIgnoreCase(actual.outcome())) {
      failures.add("expected outcome " + expected.outcome() + " but was " + actual.outcome());
    }
    expected.contains().stream().filter(v -> !actual.body().contains(v))
        .forEach(v -> failures.add("body did not contain '" + v + "'"));
    expected.notContains().stream().filter(actual.body()::contains)
        .forEach(v -> failures.add("body unexpectedly contained '" + v + "'"));
    expected.headers().forEach((name, value) -> {
      String actualValue = actual.headers().entrySet().stream()
          .filter(e -> e.getKey().equalsIgnoreCase(name)).map(java.util.Map.Entry::getValue)
          .findFirst().orElse(null);
      if (!value.equals(actualValue)) failures.add("expected header " + name + "=" + value + " but was " + actualValue);
    });
    if (expected.maxDurationMs() != null && actual.duration().toMillis() > expected.maxDurationMs()) {
      failures.add("duration " + actual.duration().toMillis() + "ms exceeded " + expected.maxDurationMs() + "ms");
    }
    return failures;
  }

  private TargetConfig requireTarget(String name) {
    TargetConfig target = config.targets().get(name);
    if (target == null) throw new IllegalArgumentException("Scenario references unknown target '" + name + "'");
    return new TargetConfig(target.adapter(), resolve(target.baseUrl()), target.options());
  }

  private java.net.URI resolve(java.net.URI uri) {
    if (uri != null && "fixture".equalsIgnoreCase(uri.getScheme())) {
      String value = context.runtimeValues().get(uri.toString());
      if (value == null) throw new IllegalArgumentException("Fixture is unavailable: " + uri);
      return java.net.URI.create(value);
    }
    return uri;
  }

  private void guardDynamicUris(Object value) {
    if (value instanceof String string) {
      try {
        java.net.URI uri = java.net.URI.create(string);
        if (uri.isAbsolute() && Set.of("http", "https").contains(uri.getScheme().toLowerCase(Locale.ROOT))) {
          ProductionGuard.check(uri, context.allowProduction());
        }
      } catch (IllegalArgumentException ex) {
        if (string.startsWith("http://") || string.startsWith("https://")) throw ex;
      }
    } else if (value instanceof Map<?, ?> map) {
      map.values().forEach(this::guardDynamicUris);
    } else if (value instanceof List<?> list) {
      list.forEach(this::guardDynamicUris);
    }
  }

  private static AdapterResult reportSafe(AdapterResult result) {
    Map<String, String> outputs = result.outputs().entrySet().stream()
        .filter(entry -> !isRuntimeOnlyOutput(entry.getKey()))
        .collect(java.util.stream.Collectors.toUnmodifiableMap(
            Map.Entry::getKey, Map.Entry::getValue));
    return new AdapterResult(
        result.outcome(), result.statusCode(), result.body(), result.headers(), result.duration(),
        result.evidence(), outputs);
  }

  /**
   * Outputs that later steps may consume but reports must never contain: secrets, certificates,
   * and business documents carried between steps as {@code *Base64} values.
   */
  static boolean isRuntimeOnlyOutput(String name) {
    String normalized = name.toLowerCase(Locale.ROOT);
    return normalized.contains("privatekey")
        || normalized.contains("password")
        || normalized.contains("secret")
        || normalized.endsWith("base64");
  }

  private static long number(Object value, long fallback) {
    return value instanceof Number number ? number.longValue() : fallback;
  }

  private static ScenarioRunResult result(Scenario scenario, ScenarioStatus status, String message,
      Instant started, List<StepRunResult> steps) {
    return new ScenarioRunResult(scenario.metadata().name(), status, message,
        Duration.between(started, Instant.now()), steps, scenario.metadata().tags());
  }
}
