package io.github.vinitthummar.peppollab.validation;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A rule failure reduced to report-safe fields.
 *
 * @param ruleId stable identifier, e.g. {@code BR-CO-15}, {@code XSD:cvc-complex-type.2.4.a}, or a
 *     laboratory check such as {@code LAB-PROFILE-CUSTOMIZATION-ID}
 * @param severity {@code ERROR} or {@code WARNING}
 * @param location XPath or line/column of the failing node; never document content
 * @param source rule artefact or laboratory check that reported the failure
 */
public record RuleViolation(String ruleId, String severity, String location, String source) {
  public Map<String, Object> asEvidence() {
    Map<String, Object> values = new LinkedHashMap<>();
    values.put("ruleId", ruleId);
    values.put("severity", severity);
    values.put("location", location);
    values.put("source", source);
    return values;
  }

  public String summary() {
    return ruleId + " at " + location;
  }
}
