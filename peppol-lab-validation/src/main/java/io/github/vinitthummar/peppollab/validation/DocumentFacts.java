package io.github.vinitthummar.peppollab.validation;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

/**
 * Routing-relevant facts read from a UBL business document. Only identifiers needed to select,
 * check, and route the document are extracted; amounts, names, and free text are never read.
 *
 * @param rootNamespace root element namespace
 * @param rootLocalName root element local name
 * @param customizationId {@code cbc:CustomizationID}, or null
 * @param profileId {@code cbc:ProfileID}, or null
 * @param senderEndpoint seller {@code cbc:EndpointID} as a participant identifier, or null
 * @param receiverEndpoint buyer {@code cbc:EndpointID} as a participant identifier, or null
 * @param sellerCountry seller postal country code (SBDH COUNTRY_C1), or null
 */
record DocumentFacts(
    String rootNamespace,
    String rootLocalName,
    String customizationId,
    String profileId,
    Participant senderEndpoint,
    Participant receiverEndpoint,
    String sellerCountry) {
  static final String PARTICIPANT_SCHEME = "iso6523-actorid-upis";
  private static final String CAC =
      "urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2";
  private static final String CBC =
      "urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2";

  /** A Peppol participant identifier built from a UBL {@code cbc:EndpointID}. */
  record Participant(String scheme, String value) {}

  /**
   * Parses a document without resolving DTDs or external entities.
   *
   * @throws NotWellFormedException when the bytes are not acceptable, well-formed XML
   */
  static DocumentFacts read(byte[] document) throws NotWellFormedException {
    Element root;
    try {
      DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
      factory.setNamespaceAware(true);
      factory.setXIncludeAware(false);
      factory.setExpandEntityReferences(false);
      factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
      factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
      factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
      factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
      var builder = factory.newDocumentBuilder();
      builder.setErrorHandler(new DefaultHandler() {
        @Override public void fatalError(SAXParseException ex) throws SAXException {
          throw ex;
        }
      });
      root = builder.parse(new ByteArrayInputStream(document)).getDocumentElement();
    } catch (SAXParseException ex) {
      throw new NotWellFormedException(ex.getLineNumber(), ex.getColumnNumber());
    } catch (SAXException | IOException ex) {
      throw new NotWellFormedException(-1, -1);
    } catch (ParserConfigurationException ex) {
      throw new IllegalStateException("Secure XML parser is unavailable", ex);
    }

    Element seller = path(root, "AccountingSupplierParty", "Party");
    Element buyer = path(root, "AccountingCustomerParty", "Party");
    return new DocumentFacts(
        root.getNamespaceURI(),
        root.getLocalName(),
        text(child(root, CBC, "CustomizationID")),
        text(child(root, CBC, "ProfileID")),
        endpoint(seller),
        endpoint(buyer),
        text(child(path(seller, "PostalAddress", "Country"), CBC, "IdentificationCode")));
  }

  private static Participant endpoint(Element party) {
    Element endpoint = child(party, CBC, "EndpointID");
    String value = text(endpoint);
    if (value == null) return null;
    String scheme = endpoint.getAttribute("schemeID").strip();
    return new Participant(PARTICIPANT_SCHEME, scheme.isEmpty() ? value : scheme + ":" + value);
  }

  private static Element path(Element start, String... aggregates) {
    Element current = start;
    for (String name : aggregates) current = child(current, CAC, name);
    return current;
  }

  private static Element child(Element parent, String namespace, String localName) {
    if (parent == null) return null;
    for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
      if (node instanceof Element element
          && namespace.equals(element.getNamespaceURI())
          && localName.equals(element.getLocalName())) {
        return element;
      }
    }
    return null;
  }

  private static String text(Element element) {
    if (element == null) return null;
    String value = element.getTextContent();
    return value == null || value.isBlank() ? null : value.strip();
  }

  /** The document could not be parsed safely. Carries only a location, never content. */
  static final class NotWellFormedException extends Exception {
    private final int line;
    private final int column;

    NotWellFormedException(int line, int column) {
      super("Document is not well-formed XML or declares a DOCTYPE");
      this.line = line;
      this.column = column;
    }

    String location() {
      return line < 0 ? "document" : "line " + line + ", column " + column;
    }
  }
}
