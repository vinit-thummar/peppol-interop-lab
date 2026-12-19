package io.github.vinitthummar.peppollab.adapters;

import java.security.Key;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.util.HexFormat;
import java.util.List;
import javax.xml.crypto.AlgorithmMethod;
import javax.xml.crypto.KeySelector;
import javax.xml.crypto.KeySelectorException;
import javax.xml.crypto.KeySelectorResult;
import javax.xml.crypto.XMLCryptoContext;
import javax.xml.crypto.dsig.XMLSignature;
import javax.xml.crypto.dsig.XMLSignatureFactory;
import javax.xml.crypto.dsig.dom.DOMValidateContext;
import javax.xml.crypto.dsig.keyinfo.KeyInfo;
import javax.xml.crypto.dsig.keyinfo.X509Data;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * Verifies the enveloped XML signature of Peppol SMP 1.x {@code SignedServiceMetadata}.
 *
 * <p>The signature must cover the whole document ({@code Reference URI=""}) and be made with the
 * certificate in its {@code KeyInfo}. This proves integrity and the signer's identity. Whether that
 * signer is trusted is a separate decision: the caller can pin a fingerprint. Validation uses the
 * JDK's secure-validation mode.
 */
final class SmpSignature {
  enum Status { VALID, INVALID, ABSENT }

  record Result(Status status, String signerSha256, String signerSubject, String reason) {}

  private SmpSignature() {}

  static Result verify(Document document) {
    Element root = document.getDocumentElement();
    Element signature = null;
    for (Node child = root.getFirstChild(); child != null; child = child.getNextSibling()) {
      if (child instanceof Element element
          && XMLSignature.XMLNS.equals(element.getNamespaceURI())
          && "Signature".equals(element.getLocalName())) {
        if (signature != null) return invalid("more than one signature");
        signature = element;
      }
    }
    if (signature == null) return new Result(Status.ABSENT, null, null, "no ds:Signature");

    CertificateSelector selector = new CertificateSelector();
    try {
      DOMValidateContext context = new DOMValidateContext(selector, signature);
      context.setProperty("org.jcp.xml.dsig.secureValidation", Boolean.TRUE);
      XMLSignature parsed = XMLSignatureFactory.getInstance("DOM").unmarshalXMLSignature(context);
      List<?> references = parsed.getSignedInfo().getReferences();
      if (references.size() != 1
          || !"".equals(((javax.xml.crypto.dsig.Reference) references.getFirst()).getURI())) {
        return invalid("signature does not reference the whole document");
      }
      boolean valid = parsed.validate(context);
      X509Certificate signer = selector.certificate;
      String fingerprint = signer == null ? null : HexFormat.of().formatHex(
          MessageDigest.getInstance("SHA-256").digest(signer.getEncoded()));
      String subject = signer == null ? null : signer.getSubjectX500Principal().getName();
      return valid
          ? new Result(Status.VALID, fingerprint, subject, null)
          : new Result(Status.INVALID, fingerprint, subject, "signature value or digest mismatch");
    } catch (Exception ex) {
      return invalid(ex.getClass().getSimpleName()
          + (ex.getMessage() == null ? "" : ": " + ex.getMessage()));
    }
  }

  private static Result invalid(String reason) {
    return new Result(Status.INVALID, null, null, reason);
  }

  /** Uses the first X.509 certificate in KeyInfo and remembers it for reporting. */
  private static final class CertificateSelector extends KeySelector {
    private X509Certificate certificate;

    @Override
    public KeySelectorResult select(
        KeyInfo keyInfo, Purpose purpose, AlgorithmMethod method, XMLCryptoContext context)
        throws KeySelectorException {
      if (keyInfo == null) throw new KeySelectorException("Signature has no KeyInfo");
      for (Object content : keyInfo.getContent()) {
        if (!(content instanceof X509Data data)) continue;
        for (Object item : data.getContent()) {
          if (item instanceof X509Certificate found) {
            certificate = found;
            Key key = found.getPublicKey();
            return () -> key;
          }
        }
      }
      throw new KeySelectorException("Signature KeyInfo has no X.509 certificate");
    }
  }
}
