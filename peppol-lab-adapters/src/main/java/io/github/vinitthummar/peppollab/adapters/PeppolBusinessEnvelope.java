package io.github.vinitthummar.peppollab.adapters;

import com.helger.peppol.sbdh.PeppolSBDHData;
import com.helger.peppol.sbdh.PeppolSBDHDataReadException;
import com.helger.peppol.sbdh.PeppolSBDHDataReader;
import com.helger.peppol.sbdh.PeppolSBDHDataWriter;
import com.helger.peppol.sbdh.EPeppolMLSType;
import com.helger.peppolid.factory.PeppolIdentifierFactory;
import com.helger.sbdh.SBDMarshaller;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.apache.xml.security.c14n.Canonicalizer;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * Builds and reads the Peppol Business Message Envelope (SBDH 2.0) with the peppol-commons
 * reference implementation, and computes a content digest that survives envelope wrapping.
 *
 * <p>The digest is SHA-256 over the Exclusive XML Canonicalization (without comments) of the
 * business document root element, after whitespace-only text nodes inside element-only content
 * are removed. Wrapping a document in an SBDH changes its bytes and SBDH readers may drop that
 * insignificant indentation, but the normalized canonical form is unchanged, so sender and
 * receiver can prove they handled the same invoice without either side putting it into evidence.
 * Leaf values, including whitespace-only leaf values, are preserved and therefore protected.
 */
final class PeppolBusinessEnvelope {
  static final String SBD_NAMESPACE =
      "http://www.unece.org/cefact/namespaces/StandardBusinessDocumentHeader";

  private PeppolBusinessEnvelope() {}

  /**
   * Routing data for one envelope; identifiers are {@code scheme::value}.
   *
   * @param mlsType SBDH {@code MLS_TYPE} scope ({@code ALWAYS_SEND} or {@code FAILURE_ONLY}), or
   *     null to leave it out, which receivers treat as {@code FAILURE_ONLY}
   */
  record Routing(
      String sender,
      String receiver,
      String documentType,
      String process,
      String countryC1,
      String instanceIdentifier,
      String mlsType) {
    Routing(String sender, String receiver, String documentType, String process, String countryC1,
        String instanceIdentifier) {
      this(sender, receiver, documentType, process, countryC1, instanceIdentifier, null);
    }
  }

  /** What a receiver can establish from an envelope without exposing the document. */
  record Observation(Map<String, String> values) {}

  static Element parse(byte[] xml) throws IOException {
    try {
      DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
      factory.setNamespaceAware(true);
      factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
      factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
      factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
      return factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml)).getDocumentElement();
    } catch (Exception ex) {
      throw new IOException("Business document is not well-formed XML", ex);
    }
  }

  static byte[] wrap(byte[] businessDocument, Routing routing) throws IOException {
    Element document = parse(businessDocument);
    PeppolSBDHData data = PeppolSBDHData.createUBL21(document, PeppolIdentifierFactory.INSTANCE);
    String[] sender = split(routing.sender(), "sender");
    String[] receiver = split(routing.receiver(), "receiver");
    String[] documentType = split(routing.documentType(), "documentType");
    String[] process = split(routing.process(), "process");
    data.setSender(sender[0], sender[1])
        .setReceiver(receiver[0], receiver[1])
        .setDocumentType(documentType[0], documentType[1])
        .setProcess(process[0], process[1])
        .setCountryC1(routing.countryC1())
        .setInstanceIdentifier(routing.instanceIdentifier());
    if (routing.mlsType() != null) {
      EPeppolMLSType mlsType = EPeppolMLSType.getFromIDOrNull(routing.mlsType());
      if (mlsType == null) {
        throw new IOException("Unsupported mlsType '" + routing.mlsType()
            + "'; use ALWAYS_SEND or FAILURE_ONLY");
      }
      data.setMLSType(mlsType);
    }
    StringBuilder missing = new StringBuilder();
    if (!data.areAllFieldsSet(field -> missing.append(field).append(' '))) {
      throw new IOException("SBDH is incomplete: " + missing.toString().strip());
    }
    byte[] bytes = new SBDMarshaller().getAsBytes(
        new PeppolSBDHDataWriter().createStandardBusinessDocument(data));
    if (bytes == null) throw new IOException("SBDH could not be serialized");
    return bytes;
  }

  /**
   * Reads an envelope with the reference reader, which applies the Peppol SBDH value checks.
   *
   * @throws PeppolSBDHDataReadException when the envelope violates the specification
   */
  static Observation read(byte[] envelope) throws IOException, PeppolSBDHDataReadException {
    PeppolSBDHData data = new PeppolSBDHDataReader(PeppolIdentifierFactory.INSTANCE)
        .extractData(new ByteArrayInputStream(envelope));
    Map<String, String> values = new LinkedHashMap<>();
    values.put("sbdhInstanceIdentifier", data.getInstanceIdentifier());
    values.put("sbdhSender", data.getSenderScheme() + "::" + data.getSenderValue());
    values.put("sbdhReceiver", data.getReceiverScheme() + "::" + data.getReceiverValue());
    values.put("sbdhDocumentType", data.getDocumentTypeScheme() + "::" + data.getDocumentTypeValue());
    values.put("sbdhProcess", data.getProcessScheme() + "::" + data.getProcessValue());
    values.put("sbdhCountryC1", data.getCountryC1());
    values.put("sbdhStandard", data.getStandard());
    values.put("sbdhType", data.getType());
    values.put("sbdhTypeVersion", data.getTypeVersion());
    if (data.hasMLSType()) values.put("sbdhMlsType", data.getMLSType().getID());
    values.put("businessDocumentC14nSha256", canonicalSha256(data.getBusinessMessageNoClone()));
    return new Observation(values);
  }

  static boolean isEnvelope(byte[] payload) {
    try {
      Element root = parse(payload);
      return SBD_NAMESPACE.equals(root.getNamespaceURI())
          && "StandardBusinessDocument".equals(root.getLocalName());
    } catch (IOException ex) {
      return false;
    }
  }

  static String canonicalSha256(byte[] businessDocument) throws IOException {
    return canonicalSha256(parse(businessDocument));
  }

  static String canonicalSha256(Element element) throws IOException {
    try {
      // Let WSS4J own Santuario initialisation: a bare Init.init() first would skip its line-break
      // setting and error-message bundle, which the AS4 stack relies on later in the same JVM.
      org.apache.wss4j.common.crypto.WSProviderConfig.init();
      Element normalized = (Element) element.cloneNode(true);
      removeInsignificantWhitespace(normalized);
      ByteArrayOutputStream canonical = new ByteArrayOutputStream();
      Canonicalizer.getInstance(Canonicalizer.ALGO_ID_C14N_EXCL_OMIT_COMMENTS)
          .canonicalizeSubtree(normalized, canonical);
      return sha256(canonical.toByteArray());
    } catch (org.apache.xml.security.exceptions.XMLSecurityException ex) {
      throw new IOException("Exclusive canonicalization failed", ex);
    }
  }

  /** Removes whitespace-only text nodes from elements that also contain child elements. */
  private static void removeInsignificantWhitespace(Element element) {
    boolean hasElementChildren = false;
    for (Node child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
      if (child.getNodeType() == Node.ELEMENT_NODE) {
        hasElementChildren = true;
        break;
      }
    }
    Node child = element.getFirstChild();
    while (child != null) {
      Node next = child.getNextSibling();
      if (child instanceof Element nested) {
        removeInsignificantWhitespace(nested);
      } else if (hasElementChildren
          && child.getNodeType() == Node.TEXT_NODE
          && child.getNodeValue().isBlank()) {
        element.removeChild(child);
      }
      child = next;
    }
  }

  static String sha256(byte[] value) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 is unavailable", ex);
    }
  }

  private static String[] split(String identifier, String name) throws IOException {
    int separator = identifier == null ? -1 : identifier.indexOf("::");
    if (separator <= 0) {
      throw new IOException("SBDH " + name + " must be a 'scheme::value' identifier");
    }
    return new String[] {identifier.substring(0, separator), identifier.substring(separator + 2)};
  }
}
