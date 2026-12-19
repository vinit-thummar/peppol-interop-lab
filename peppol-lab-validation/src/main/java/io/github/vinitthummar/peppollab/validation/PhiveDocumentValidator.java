package io.github.vinitthummar.peppollab.validation;

import com.helger.diagnostics.error.IError;
import com.helger.diagnostics.error.level.EErrorLevel;
import com.helger.diver.api.coord.DVRCoordinate;
import com.helger.io.resource.inmemory.ReadableResourceByteArray;
import com.helger.phive.api.execute.ValidationExecutionManager;
import com.helger.phive.api.executorset.IValidationExecutorSet;
import com.helger.phive.api.executorset.ValidationExecutorSetRegistry;
import com.helger.phive.api.result.ValidationResult;
import com.helger.phive.api.result.ValidationResultList;
import com.helger.phive.api.validity.IValidityDeterminator;
import com.helger.phive.peppol.PeppolValidation;
import com.helger.phive.peppol.pint.PeppolValidationPint;
import com.helger.phive.xml.source.IValidationSourceXML;
import com.helger.phive.xml.source.ValidationSourceXML;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Executes a pinned PHIVE validation executor set (XSD plus the official Schematron layers) and
 * reduces the outcome to stable rule identifiers and locations.
 *
 * <p>Rule messages are deliberately not copied: Schematron and XSD messages may quote document
 * values. Rule IDs identify the official rule text, and locations point to the failing node.
 */
final class PhiveDocumentValidator {
  /** Xerces message key, e.g. {@code [SAX] cvc-datatype-valid.1.2.1: 'x' is not ...}. */
  private static final Pattern XSD_KEY =
      Pattern.compile("^(?:\\[[A-Za-z]+\\]\\s*)?((?:cvc|s4s|src|sch-props|ct-props)-[A-Za-z0-9.-]+):");
  private static volatile ValidationExecutorSetRegistry<IValidationSourceXML> registry;

  private PhiveDocumentValidator() {}

  /** Returns the official display name of a rule set, or null when it is not available. */
  static String rulesetName(String rulesetId) {
    IValidationExecutorSet<IValidationSourceXML> set = find(rulesetId);
    return set == null ? null : set.getDisplayName();
  }

  static Result validate(byte[] document, String rulesetId) throws RulesetUnavailableException {
    IValidationExecutorSet<IValidationSourceXML> set = find(rulesetId);
    if (set == null) {
      throw new RulesetUnavailableException(
          "Rule set '" + rulesetId + "' is not available in this build");
    }
    if (set.getStatus().isDeprecated()) {
      throw new RulesetUnavailableException(
          "Rule set '" + rulesetId + "' is marked deprecated by its publisher");
    }

    long started = System.nanoTime();
    ValidationResultList results;
    try {
      // A neutral resource name keeps local file paths out of PHIVE locations.
      results = ValidationExecutionManager.executeValidation(
          IValidityDeterminator.createDefault(),
          set,
          ValidationSourceXML.create(new ReadableResourceByteArray("document.xml", document, false)),
          Locale.ROOT);
    } catch (RuntimeException ex) {
      throw new RulesetUnavailableException(
          "Rule set '" + rulesetId + "' could not be executed: " + ex.getClass().getSimpleName());
    }

    List<RuleViolation> errors = new ArrayList<>();
    List<RuleViolation> warnings = new ArrayList<>();
    List<Artefact> artefacts = new ArrayList<>();
    for (ValidationResult result : results) {
      String artefact = result.getValidationArtefact().getRuleResourcePath();
      boolean xsd = result.getValidationArtefact().getValidationType().getBaseType().name()
          .contains("XSD");
      artefacts.add(new Artefact(
          artefact,
          result.getValidationArtefact().getValidationType().getID(),
          result.getValidity().name()));
      for (IError error : result.getErrorList()) {
        boolean isError = error.getErrorLevel().isGE(EErrorLevel.ERROR);
        String ruleId = error.getErrorID();
        if (!xsd && (ruleId == null || ruleId.isBlank())) {
          // Schematron rules always carry an ID. An ID-less error is an executor failure (for
          // example a missing XSLT or JAXB runtime), never a verdict about the document.
          if (isError) {
            throw new RulesetUnavailableException(
                "Rule set '" + rulesetId + "' failed while executing " + artefact);
          }
          continue;
        }
        RuleViolation violation = xsd
            ? new RuleViolation(xsdRuleId(error), severity(error), xsdLocation(error), artefact)
            : new RuleViolation(ruleId, severity(error), schematronLocation(error), artefact);
        (isError ? errors : warnings).add(violation);
      }
    }
    return new Result(
        rulesetId,
        set.getDisplayName(),
        errors.isEmpty(),
        List.copyOf(errors),
        List.copyOf(warnings),
        List.copyOf(artefacts),
        (System.nanoTime() - started) / 1_000_000);
  }

  private static IValidationExecutorSet<IValidationSourceXML> find(String rulesetId) {
    DVRCoordinate coordinate = DVRCoordinate.parseOrNull(rulesetId);
    return coordinate == null ? null : registry().getOfID(coordinate);
  }

  private static ValidationExecutorSetRegistry<IValidationSourceXML> registry() {
    ValidationExecutorSetRegistry<IValidationSourceXML> current = registry;
    if (current == null) {
      synchronized (PhiveDocumentValidator.class) {
        current = registry;
        if (current == null) {
          current = new ValidationExecutorSetRegistry<>();
          PeppolValidation.initStandard(current);
          PeppolValidationPint.initPeppolPint(current);
          registry = current;
        }
      }
    }
    return current;
  }

  private static String severity(IError error) {
    return error.getErrorLevel().isGE(EErrorLevel.ERROR) ? "ERROR" : "WARNING";
  }

  private static String xsdRuleId(IError error) {
    String text = error.getErrorText(Locale.ROOT);
    Matcher matcher = XSD_KEY.matcher(text == null ? "" : text.strip());
    return "XSD:" + (matcher.find() ? matcher.group(1) : "schema");
  }

  private static String xsdLocation(IError error) {
    var location = error.getErrorLocation();
    if (location == null || location.getLineNumber() < 0) return "document";
    return "line " + location.getLineNumber()
        + (location.getColumnNumber() < 0 ? "" : ", column " + location.getColumnNumber());
  }

  private static String schematronLocation(IError error) {
    String field = error.getErrorFieldName();
    return field == null || field.isBlank() ? "document" : field;
  }

  /** Outcome of one rule-set execution. */
  record Result(
      String rulesetId,
      String rulesetName,
      boolean valid,
      List<RuleViolation> errors,
      List<RuleViolation> warnings,
      List<Artefact> artefacts,
      long durationMs) {}

  /** One executed validation layer (XSD or Schematron) and its validity. */
  record Artefact(String path, String type, String validity) {}

  /** The pinned rule set is missing or failed to execute; this is never a document verdict. */
  static final class RulesetUnavailableException extends Exception {
    RulesetUnavailableException(String message) {
      super(message);
    }
  }
}
