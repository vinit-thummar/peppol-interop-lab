package io.github.vinitthummar.peppollab.core;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.github.vinitthummar.peppollab.api.AdapterResult;
import io.github.vinitthummar.peppollab.api.Evidence;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Writes {@code results.json}, {@code junit.xml} and the route summaries.
 *
 * <p>Route summaries keep the contract status (did the scenario's expectations hold?) apart from
 * the observed result (how far the route got and where it stopped). They carry identifiers,
 * digests, stable rule IDs and locations only: never document content, keys, or credentials.
 */
public final class ReportWriter {
  static final String ROUTE_COMPLETED = "ROUTE_COMPLETED";
  static final String STOPPED = "STOPPED";
  private static final int MAX_LISTED_VIOLATIONS = 10;

  private final ObjectMapper json = new ObjectMapper().findAndRegisterModules()
      .enable(SerializationFeature.INDENT_OUTPUT);

  public void write(RunReport report, Path outputDirectory) throws IOException {
    Files.createDirectories(outputDirectory);
    json.writeValue(outputDirectory.resolve("results.json").toFile(), report);
    Files.writeString(outputDirectory.resolve("junit.xml"), junit(report), StandardCharsets.UTF_8);
    List<RouteSummary> routes = routeSummaries(report);
    json.writeValue(outputDirectory.resolve("route-summary.json").toFile(), routes);
    Files.writeString(
        outputDirectory.resolve("route-summary.txt"), routeText(routes), StandardCharsets.UTF_8);
  }

  /**
   * Short diagnostic lines for the console: where a route stopped, which profile and rule set
   * applied, and the first rule violations. Empty for scenarios that neither prove a route nor
   * validate a document.
   */
  public static List<String> consoleDetail(ScenarioRunResult scenario) {
    List<String> lines = new ArrayList<>();
    RouteSummary route = isRoute(scenario) ? routeSummary(scenario) : null;
    if (route != null) lines.add(routeLine(route));
    DocumentSummary document = route != null ? route.document() : document(scenario);
    if (document != null) {
      lines.add(documentLine(document));
      document.violations().stream().limit(3)
          .forEach(violation -> lines.add(violationLine(violation)));
    }
    if (route != null && !route.observations().isEmpty()) {
      lines.add(observationLine(route.observations()));
    }
    return lines;
  }

  static String stage(String action) {
    if (action == null || action.isBlank()) return "other";
    // The lab's own AS4 inbox receives (for example the MLS); it is not the delivery hop.
    if (action.startsWith("as4.inbox.")) return "as4-inbox";
    String prefix = action.contains(".") ? action.substring(0, action.indexOf('.')) : action;
    return "document".equals(prefix) ? "validation" : prefix;
  }

  private static boolean isRoute(ScenarioRunResult scenario) {
    return scenario.tags().contains(ScenarioEngine.ROUTE_TAG);
  }

  private static List<RouteSummary> routeSummaries(RunReport report) {
    return report.scenarios().stream()
        .filter(ReportWriter::isRoute)
        .map(ReportWriter::routeSummary)
        .toList();
  }

  private static RouteSummary routeSummary(ScenarioRunResult scenario) {
    List<RouteHop> hops = scenario.steps().stream()
        .filter(step -> !step.id().startsWith("cleanup:"))
        .map(ReportWriter::hop)
        .toList();
    RouteHop stop = hops.stream()
        .filter(hop -> !"SUCCESS".equalsIgnoreCase(hop.outcome()))
        .filter(hop -> !ScenarioEngine.NOT_RUN.equals(hop.outcome()))
        .findFirst()
        .orElse(null);
    if (stop == null) {
      // A contract failure or error without an adapter result still stops the route.
      stop = hops.stream().filter(hop -> !"PASSED".equals(hop.contractStatus())).findFirst()
          .orElse(null);
    }
    return new RouteSummary(
        scenario.name(),
        scenario.status().name(),
        stop == null ? ROUTE_COMPLETED : STOPPED,
        stop == null ? null : stop.id(),
        stop == null ? null : stop.stage(),
        stop == null ? null : stop.outcome(),
        stop == null ? null : stop.id(),
        scenario.duration().toMillis(),
        document(scenario),
        observations(scenario, hops),
        hops);
  }

  private static RouteHop hop(StepRunResult step) {
    AdapterResult actual = step.adapterResult();
    boolean notRun = actual == null && step.message() != null
        && step.message().startsWith(ScenarioEngine.NOT_RUN);
    String outcome = notRun ? ScenarioEngine.NOT_RUN
        : actual == null ? step.status().name() : actual.outcome();
    long durationMs = actual == null ? 0 : actual.duration().toMillis();
    Map<String, String> outputs = actual == null ? Map.of() : actual.outputs();
    String observation;
    if (notRun || actual == null) {
      observation = abbreviated(step.message(), 240);
    } else {
      observation = "SUCCESS".equalsIgnoreCase(outcome) ? null : abbreviated(actual.body(), 240);
    }
    return new RouteHop(
        step.id(), stage(step.action()), step.status().name(), outcome, durationMs, outputs,
        observation);
  }

  private static DocumentSummary document(ScenarioRunResult scenario) {
    for (StepRunResult step : scenario.steps()) {
      if (step.adapterResult() == null) continue;
      for (Evidence evidence : step.adapterResult().evidence()) {
        if (!"document.validation".equals(evidence.type())) continue;
        Map<String, Object> attributes = evidence.attributes();
        List<Map<String, String>> violations = new ArrayList<>();
        if (attributes.get("violations") instanceof List<?> listed) {
          for (Object item : listed) {
            if (!(item instanceof Map<?, ?> violation)) continue;
            if (violations.size() == MAX_LISTED_VIOLATIONS) break;
            Map<String, String> safe = new LinkedHashMap<>();
            for (String key : List.of("ruleId", "severity", "location")) {
              if (violation.get(key) != null) safe.put(key, String.valueOf(violation.get(key)));
            }
            violations.add(safe);
          }
        }
        return new DocumentSummary(
            step.id(),
            text(attributes, "verdict"),
            text(attributes, "profile"),
            text(attributes, "release"),
            text(attributes, "specificationVersion"),
            text(attributes, "rulesetId"),
            text(attributes, "ruleArtifact"),
            text(attributes, "deliveryProof"),
            text(attributes, "documentSha256"),
            number(attributes, "errorCount"),
            number(attributes, "warningCount"),
            violations);
      }
    }
    return null;
  }

  /**
   * The AS4 receipt and business acceptance are separate observations: a signed receipt proves
   * the receiving AP accepted the message, not that the buyer accepted the invoice.
   */
  private static Map<String, String> observations(ScenarioRunResult scenario, List<RouteHop> hops) {
    Map<String, String> observations = new LinkedHashMap<>();
    RouteHop delivery = hops.stream().filter(hop -> "as4".equals(hop.stage())).reduce(
        (first, second) -> second).orElse(null);
    if (delivery == null) return observations;
    if (ScenarioEngine.NOT_RUN.equals(delivery.outcome())) {
      observations.put("as4Receipt", ScenarioEngine.NOT_RUN);
      observations.put("businessAcceptance", ScenarioEngine.NOT_RUN);
      return observations;
    }
    Map<String, String> outputs = delivery.outputs();
    observations.put("as4Receipt", outputs.containsKey("receiptMessageId") ? "RECEIVED" : "NOT_RECEIVED");
    if (outputs.containsKey("receiptMessageId")) {
      observations.put("receiptMessageId", outputs.get("receiptMessageId"));
    }
    if (outputs.containsKey("receiverCorrelation")) {
      observations.put("receiverCorrelation", outputs.get("receiverCorrelation"));
    }
    if (outputs.containsKey("sbdhInstanceIdentifier")) {
      observations.put("sbdhInstanceIdentifier", outputs.get("sbdhInstanceIdentifier"));
    }
    // A real receiving AP is observed by a later step (for example phoss.inbound.observe); its
    // verdict replaces the transport hop's NOT_AVAILABLE.
    for (RouteHop later : hops.subList(hops.indexOf(delivery) + 1, hops.size())) {
      String verdict = later.outputs().get("receiverCorrelation");
      if (verdict != null && !ScenarioEngine.NOT_RUN.equals(later.outcome())) {
        observations.put("receiverCorrelation", verdict);
        observations.put("receiverObservedBy", later.id());
      }
    }
    // The Message Level Status is the receiving AP's answer about the message, observed by a later
    // step (for example phoss.mls.observe). It is not the buyer's business acceptance.
    for (RouteHop later : hops.subList(hops.indexOf(delivery) + 1, hops.size())) {
      String observation = later.outputs().get("mlsObservation");
      if (observation == null || ScenarioEngine.NOT_RUN.equals(later.outcome())) continue;
      String code = later.outputs().get("mlsResponseCode");
      observations.put("mls", "VERIFIED".equals(observation) && code != null ? code : observation);
      observations.put("mlsObservedBy", later.id());
      String transmission = later.outputs().get("mlsTransmissionStatus");
      if (transmission != null) observations.put("mlsTransmission", transmission);
    }
    observations.put("businessAcceptance", outputs.getOrDefault("businessAcceptance", "NOT_OBSERVED"));
    return observations;
  }

  private static String routeText(List<RouteSummary> routes) {
    StringBuilder text = new StringBuilder("PEPPOL ROUTE PROOF\n");
    if (routes.isEmpty()) return text.append("No route-proof scenarios were executed.\n").toString();
    for (RouteSummary route : routes) {
      text.append('\n').append(route.contractStatus()).append("  ").append(route.scenario())
          .append("  ").append(route.durationMs()).append(" ms");
      if (route.observedFailureHop() != null) {
        text.append("  observed-failure=").append(route.observedFailureHop());
      }
      text.append('\n');
      text.append("  ").append(routeLine(route)).append('\n');
      if (route.document() != null) {
        text.append("  ").append(documentLine(route.document())).append('\n');
        route.document().violations().forEach(
            violation -> text.append("  ").append(violationLine(violation)).append('\n'));
      }
      for (RouteHop hop : route.hops()) {
        text.append("  ").append(hop.contractStatus()).append("  ").append(hop.id())
            .append("  [").append(hop.outcome()).append("]  stage=").append(hop.stage())
            .append("  ").append(hop.durationMs()).append(" ms");
        String decision = decision(hop.outputs());
        if (!decision.isBlank()) text.append("  ").append(decision);
        if (hop.observation() != null && !hop.observation().isBlank()) {
          text.append("  ").append(hop.observation());
        }
        text.append('\n');
      }
      if (!route.observations().isEmpty()) {
        text.append("  ").append(observationLine(route.observations())).append('\n');
      }
    }
    return text.toString();
  }

  private static String routeLine(RouteSummary route) {
    String line = "contract=" + route.contractStatus() + " observed=" + route.observedResult();
    if (route.stoppedAt() != null) {
      line += " stopped-at=" + route.stoppedAt() + " stage=" + route.stoppedAtStage()
          + " outcome=" + route.stoppedOutcome();
    }
    return line;
  }

  private static String documentLine(DocumentSummary document) {
    return "profile=" + document.profile() + "@" + document.release()
        + " ruleset=" + document.rulesetId()
        + " rules=" + document.ruleArtifact()
        + " delivery-proof=" + document.deliveryProof()
        + " verdict=" + document.verdict()
        + " errors=" + document.errorCount() + " warnings=" + document.warningCount();
  }

  private static String violationLine(Map<String, String> violation) {
    return "rule " + violation.get("ruleId") + " [" + violation.getOrDefault("severity", "?")
        + "] at " + violation.getOrDefault("location", "?");
  }

  private static String observationLine(Map<String, String> observations) {
    StringBuilder line = new StringBuilder("observations:");
    observations.forEach((key, value) -> line.append(' ').append(key).append('=').append(value));
    return line.toString();
  }

  private static String decision(Map<String, String> outputs) {
    for (String key : List.of(
        "smpBaseUrl", "endpointUrl", "receiverCertificateSha256", "messageId",
        "receiptMessageId", "rcode", "profileKey")) {
      String value = outputs.get(key);
      if (value != null) return key + "=" + value;
    }
    return "";
  }

  private static String abbreviated(String value, int limit) {
    if (value == null) return null;
    String singleLine = value.replaceAll("\\s+", " ").strip();
    return singleLine.length() <= limit ? singleLine : singleLine.substring(0, limit - 1) + "…";
  }

  private static String junit(RunReport report) {
    StringBuilder xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
    xml.append("<testsuite name=\"peppol-interop-lab\" tests=\"").append(report.scenarios().size())
        .append("\" failures=\"").append(report.failed()).append("\" errors=\"")
        .append(report.errors()).append("\" skipped=\"").append(report.skipped()).append("\">\n");
    for (ScenarioRunResult scenario : report.scenarios()) {
      xml.append("  <testcase name=\"").append(escape(scenario.name())).append("\" time=\"")
          .append(scenario.duration().toMillis() / 1000.0).append("\">\n");
      Map<String, String> properties = junitProperties(scenario);
      if (!properties.isEmpty()) {
        xml.append("    <properties>\n");
        properties.forEach((name, value) -> xml.append("      <property name=\"")
            .append(escape(name)).append("\" value=\"").append(escape(value)).append("\"/>\n"));
        xml.append("    </properties>\n");
      }
      String detail = escape(String.join("\n", failureDetail(scenario)));
      switch (scenario.status()) {
        case FAILED -> xml.append("    <failure message=\"").append(escape(scenario.message()))
            .append("\">").append(detail).append("</failure>\n");
        case ERROR -> xml.append("    <error message=\"").append(escape(scenario.message()))
            .append("\">").append(detail).append("</error>\n");
        case SKIPPED -> xml.append("    <skipped message=\"").append(escape(scenario.message())).append("\"/>\n");
        default -> { }
      }
      xml.append("  </testcase>\n");
    }
    return xml.append("</testsuite>\n").toString();
  }

  private static Map<String, String> junitProperties(ScenarioRunResult scenario) {
    Map<String, String> properties = new LinkedHashMap<>();
    RouteSummary route = isRoute(scenario) ? routeSummary(scenario) : null;
    if (route != null) {
      properties.put("contractStatus", route.contractStatus());
      properties.put("observedResult", route.observedResult());
      if (route.stoppedAt() != null) {
        properties.put("stoppedAt", route.stoppedAt());
        properties.put("stoppedAtStage", route.stoppedAtStage());
        properties.put("stoppedOutcome", route.stoppedOutcome());
      }
    }
    DocumentSummary document = route != null ? route.document() : document(scenario);
    if (document != null) {
      properties.put("profile", document.profile());
      properties.put("release", document.release());
      properties.put("rulesetId", document.rulesetId());
      properties.put("ruleArtifact", document.ruleArtifact());
      properties.put("deliveryProof", document.deliveryProof());
      properties.put("validationVerdict", document.verdict());
      if (!document.violations().isEmpty()) {
        properties.put("ruleIds", String.join(",", document.violations().stream()
            .map(violation -> violation.get("ruleId")).distinct().toList()));
      }
    }
    if (route != null) route.observations().forEach(properties::put);
    return properties;
  }

  private static List<String> failureDetail(ScenarioRunResult scenario) {
    List<String> lines = new ArrayList<>();
    for (StepRunResult step : scenario.steps()) {
      if (step.status().name().equals("PASSED")) continue;
      String outcome = step.adapterResult() == null ? "-" : step.adapterResult().outcome();
      lines.add(step.id() + " [" + stage(step.action()) + "] " + step.status() + " outcome="
          + outcome + ": " + abbreviated(step.message(), 400));
    }
    lines.addAll(consoleDetail(scenario));
    return lines;
  }

  private static String text(Map<String, Object> attributes, String key) {
    Object value = attributes.get(key);
    return value == null ? null : String.valueOf(value);
  }

  private static int number(Map<String, Object> attributes, String key) {
    return attributes.get(key) instanceof Number value ? value.intValue() : 0;
  }

  private static String escape(String value) {
    if (value == null) return "";
    return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;");
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private record RouteSummary(
      String scenario,
      String contractStatus,
      String observedResult,
      String stoppedAt,
      String stoppedAtStage,
      String stoppedOutcome,
      String observedFailureHop,
      long durationMs,
      DocumentSummary document,
      Map<String, String> observations,
      List<RouteHop> hops) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private record DocumentSummary(
      String step,
      String verdict,
      String profile,
      String release,
      String specificationVersion,
      String rulesetId,
      String ruleArtifact,
      String deliveryProof,
      String documentSha256,
      int errorCount,
      int warningCount,
      List<Map<String, String>> violations) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private record RouteHop(
      String id,
      String stage,
      String contractStatus,
      String outcome,
      long durationMs,
      Map<String, String> outputs,
      String observation) {}
}
