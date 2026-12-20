# Invoice validation and the invoice-aware Route Proof

This page covers how Peppol Interop Lab validates business documents, how a validated invoice is
carried through discovery and delivery, and what each result does and does not prove.

## Support matrix

This is exactly what the bundled scenarios test. Anything not listed here is untested.

| Profile key | Release | Specification | Rule set (VESID) | Document | Customization ID | Process ID | Countries | Test mode |
|---|---|---|---|---|---|---|---|---|
| `peppol-bis-billing-3` | `2026.5` | Peppol BIS Billing 3.0.21 with the 3.0.22 hotfix. The release is in force from 2026-08-17 and the hotfix is mandatory from 2026-12-14. | `eu.peppol.bis3:invoice:2026.5`, `eu.peppol.bis3:creditnote:2026.5` | UBL 2.1 Invoice, CreditNote | `urn:cen.eu:en16931:2017#compliant#urn:fdc:peppol.eu:2017:poacc:billing:3.0` | `urn:fdc:peppol.eu:2017:poacc:billing:01:1.0` | Any. National rules apply as the official Schematron decides. | **Local route**: validation, DNS, SMP capability, AS4 delivery, and receiver correlation |
| `peppol-bis-billing-3` | `2026.11` | Peppol BIS Billing 3.1.0, mandatory from 2027-02-22 | `eu.peppol.bis3:invoice:2026.11`, `eu.peppol.bis3:creditnote:2026.11` | UBL 2.1 Invoice, CreditNote | Same as 2026.5 | Same as 2026.5 | Any | **Local route** |
| `peppol-pint-sg-billing` | `1.4.1` | Peppol PINT Singapore 1.4.1, in force from 2026-05-25 | `org.peppol.pint.sg:invoice:1.4.1`, `org.peppol.pint.sg:creditnote:1.4.1` | UBL 2.1 Invoice, CreditNote | `urn:peppol:pint:billing-1@sg-1` | `urn:peppol:bis:billing` | SG | **Validation only** |
| `peppol-pint-ae-billing` | `2026.5` | Peppol PINT AE 1.0.4 (United Arab Emirates), rules valid from 2026-05-28 | `org.peppol.pint.ae:invoice:2026.5`, `org.peppol.pint.ae:creditnote:2026.5` | UBL 2.1 Invoice, CreditNote | `urn:peppol:pint:billing-1@ae-1` | `urn:peppol:bis:billing` | AE | **Validation only** |
| `peppol-pint-ae-billing` | `2026.11` | Peppol PINT AE 1.0.5 (United Arab Emirates), rules valid from 2026-11-17 | `org.peppol.pint.ae:invoice:2026.11`, `org.peppol.pint.ae:creditnote:2026.11` | UBL 2.1 Invoice, CreditNote | `urn:peppol:pint:billing-1@ae-1` | `urn:peppol:bis:billing` | AE | **Validation only** |
| `peppol-pint-aunz-billing` | `1.1.3` | Peppol PINT A-NZ 1.1.3 (Australia and New Zealand), rules valid from 2026-05-21 | `org.peppol.pint.aunz:invoice:1.1.3`, `org.peppol.pint.aunz:creditnote:1.1.3` | UBL 2.1 Invoice, CreditNote | `urn:peppol:pint:billing-1@aunz-1` | `urn:peppol:bis:billing` | AU, NZ | **Validation only** |
| `peppol-pint-jp-billing` | `1.1.3` | Peppol PINT JP 1.1.3 (Japan), rules valid from 2026-05-18 | `org.peppol.pint.jp:invoice:1.1.3`, `org.peppol.pint.jp:credit-note:1.1.3` | UBL 2.1 Invoice, CreditNote | `urn:peppol:pint:billing-1@jp-1` | `urn:peppol:bis:billing` | JP | **Validation only** |
| `peppol-pint-my-billing` | `1.3.1` | Peppol PINT MY 1.3.1 (Malaysia), rules valid from 2026-06-05 | `org.peppol.pint.my:invoice:1.3.1`, `org.peppol.pint.my:creditnote:1.3.1` | UBL 2.1 Invoice, CreditNote | `urn:peppol:pint:billing-1@my-1` | `urn:peppol:bis:billing` | MY | **Validation only** |
| `peppol-pint-om-billing` | `1.0.1` | Peppol PINT OM 1.0.1 (Oman), rules valid from 2026-07-17 | `org.peppol.pint.om:invoice:1.0.1`, `org.peppol.pint.om:creditnote:1.0.1` | UBL 2.1 Invoice, CreditNote | `urn:peppol:pint:billing-1@om-1` | `urn:peppol:bis:billing` | OM | **Validation only** |

| Library | Pinned version | Notes |
|---|---|---|
| `com.helger.phive.rules:phive-rules-peppol` / `phive-rules-peppol-pint` | 4.7.3 | Carries the published OpenPeppol XSD and Schematron artefacts |
| `com.helger.phive:phive-*` | 12.3.2 | Validation engine |
| `com.helger.peppol:peppol-sbdh`, `peppol-smp-client` | 13.3.0 | SBDH build and read, SML NAPTR naming |
| `com.helger.phase4` | 4.9.3 | AS4 sender and the loopback receiver |
| `com.helger.commons:ph-commons-bom` | 12.9.0 | One ph-commons line for every module |

Each release registers two UBL document kinds, `Invoice` and `CreditNote`, and the root element
selects between them. A credit note is validated with the credit note rule set of the same release
(`eu.peppol.bis3:creditnote:<release>`, or `org.peppol.pint.sg:creditnote:1.4.1`), and it is routed
with the `CreditNote-2::CreditNote##<customization>::2.1` document type identifier. Credit notes
use the same customization and process identifiers as invoices. PINT AE, A-NZ, JP, MY, and OM dates are the validity dates recorded in phive-rules 4.7.3, not a network mandate date. For A-NZ, JP, MY, and OM only the current, non-deprecated release in phive-rules is registered. PINT OM rules report an informational `BTOM-META-001` with the rule set version, which appears as one warning on every Omani document.
PINT AE 2026.3 (1.0.3) is deprecated in phive-rules and is not registered. Other BIS documents (for
example self-billing, Order, or Invoice Response), other PINT jurisdictions (for example PINT EU), and later rule releases
are not registered. Selecting one fails before anything runs (see [Errors](#errors)).

### Why these versions

These are the exact peppol-commons, PHIVE and phive-rules versions that phase4 4.9.3 is built
against, so the AS4 stack and the validator share one tested set of Helger libraries. Change them
together. Mixing lines fails at runtime with `NoSuchMethodError`. The ph-commons BOM keeps the
validation module, which does not depend on phase4, on the same line.

Each release is registered separately and selected explicitly. 2026.5 is the release in force
today, and 2026.11 becomes mandatory on 2027-02-22. Both stay registered so that an implementation
can check readiness for the next release without losing the current one. The
`invoice-bis-billing-release-difference` scenario validates one invoice under both releases. A
12-digit GLN passes 2026.5 and fails 2026.11 on `PEPPOL-COMMON-R040`, because 2026.11 requires
exactly 13 digits.

The pinned 2026.5 rules include the BIS Billing 3.0.22 hotfix, mandatory from 2026-12-14. Earlier
lab builds pinned phive-rules 4.4.2, which predates that hotfix.

## Selecting a profile

A `document.validate` step names a profile **and** a release explicitly. There is no "latest" and
no guessing from the document:

```yaml
- id: validate-invoice
  target: document-validator
  action: document.validate
  with:
    profile: peppol-bis-billing-3
    release: "2026.5"
    document: ./my-invoice.xml          # or bundled:<name>.xml, or file:/abs/path.xml
```

The adapter then:

1. Parses the document securely. DOCTYPEs and external entities are refused, and the size limit is
   16 MB.
2. Checks the root element, `cbc:CustomizationID` and `cbc:ProfileID` against the selected profile.
   A difference gives outcome `PROFILE_MISMATCH`, and no rules run.
3. Runs the pinned XSD and Schematron through PHIVE. The outcome is `SUCCESS` or `INVALID`.

Profiles and countries are many-to-many. A profile lists the countries it is scoped to (PINT SG
lists `SG`), and one country can have several profiles. The lab never decides which national rules
apply. That is left to the official Schematron for the selected release.

## Outputs

A successful validation exports the identifiers that later steps must use:

| Output | Example (BIS) |
|---|---|
| `documentTypeScheme`, `documentTypeValue`, `documentTypeIdentifier` | `busdox-docid-qns::urn:oasis:names:specification:ubl:schema:xsd:Invoice-2::Invoice##urn:cen.eu:en16931:2017#compliant#urn:fdc:peppol.eu:2017:poacc:billing:3.0::2.1` |
| `processScheme`, `processValue`, `processIdentifier` | `cenbii-procid-ubl::urn:fdc:peppol.eu:2017:poacc:billing:01:1.0` |
| `receiverParticipant*`, `senderParticipant*` | From the buyer and seller `cbc:EndpointID`, as `iso6523-actorid-upis::<schemeID>:<value>` |
| `countryC1` | Seller country, used for the SBDH `COUNTRY_C1` scope |
| `documentSha256` | Digest of the exact validated bytes |
| `profile`, `release`, `profileKey`, `rulesetId`, `deliveryProof` | Recorded in every result |

The validated bytes also pass to the AS4 step as a runtime-only output. Like keys and passwords, they
are never written to `results.json` or any other report.

## The invoice route

```text
validate (pinned rules) ─> DNS U-NAPTR for the receiver participant ─> SMP capability check
   ─> SBDH-wrapped invoice to the SMP-discovered endpoint and certificate ─> signed AS4 receipt
   ─> receiver observation correlated with what was sent
```

- **DNS.** `dns.lookup` with `participantValue` and `smlZone` derives the SML name with
  `PeppolNaptrURLProvider`. The production guard still applies to the derived name.
- **SMP.** `smp.get` with `requireProcessValue` checks that the signed service metadata names the
  validated document identifier and offers the process over `peppol-transport-as4-v2_0` inside its
  activation window. It then exports that endpoint and its certificate. If not, the outcome is
  `CAPABILITY_MISSING`. A receiver that does not publish the document at all answers with HTTP 404.
- **SMP signature.** The capability check verifies the enveloped XML signature of
  `SignedServiceMetadata` and reports `smpSignature` (`VALID`, `ABSENT`) and the signer's
  certificate fingerprint. An invalid signature always stops the route (`SMP_SIGNATURE_INVALID`).
  `requireSmpSignature: true` also rejects unsigned metadata (`SMP_SIGNATURE_MISSING`).
  `smpSignerCertificateSha256` pins the trusted signer (`SMP_SIGNATURE_UNTRUSTED`). The built-in
  fixture SMP does not sign, so its scenarios leave the requirement off. The phoss SMP route sets it.
- **AS4.** `as4.send` with `businessDocumentBase64` first refuses to send if the bytes differ from
  `expectedDocumentSha256`. It then wraps them in a Peppol SBDH built with `peppol-sbdh`, and sends
  them signed and encrypted to the discovered endpoint, encrypting for the discovered certificate.
- **Correlation.** The receiver fixture reads the SBDH back. The sender then compares the instance
  identifier, sender, receiver, document type, process, and an exclusive-C14N SHA-256 of the business
  document. A difference gives `CORRELATION_MISMATCH`.

Scenarios tagged `route-proof` stop at the first step whose outcome is not `SUCCESS`. Later hops are
recorded as `NOT_RUN` and are never executed. That is how the negative scenarios prove an invalid
invoice never reached DNS or AS4.

### Routing through a real SMP

Two actions let a scenario put a real SMP in the route without touching any Peppol network:

- `as4.receiver.describe` (direct-as4) returns the receiving AP's endpoint, transport profile, and
  public certificate, ready to publish.
- `dns.naptr.publish` (dns) adds the participant's U-NAPTR record pointing at a chosen SMP, using an
  RFC 2136 DNS UPDATE as an SML would. It only updates loopback lab DNS servers, never writes to any
  Peppol SML zone (production or test), and removes the record during cleanup.

`examples/phoss-smp/invoice-route.yaml` combines them with phoss SMP provisioning. See the README's
phoss SMP section.

### Receipt vs. business acceptance

A signed AS4 receipt proves that the receiving Access Point accepted the message. It does not prove
that the buyer accepted the invoice. Reports therefore list `as4Receipt` and `businessAcceptance`
separately. `businessAcceptance` is always `NOT_OBSERVED` today, because no Invoice Response is
exchanged.

The Message Level Status (MLS) sits between the two: it is the receiving Access Point's answer about
the message (`AP` delivered, `AB` accepted but delivery not confirmed, `RE` rejected), not the buyer's.
When a later step observes one, for example `phoss.mls.observe` (phoss AP's own record and copy) or
`as4.inbox.await-mls` (the MLS received over AS4) in `examples/phoss-ap-route`, the route summary
shows `mls=<code>` and `mlsTransmission=<status>`. A failed or unverified observation
shows `mls=NOT_OBSERVED` or `mls=MISMATCH`.

## Results and diagnostics

Every invoice scenario reports the profile, release, rule set, pinned rule artefact, and delivery
mode. Validation failures list stable rule IDs with an XPath or line/column location:

```text
PASSED   invoice-bis-billing-rule-violation
         contract=PASSED observed=STOPPED stopped-at=validate-invoice stage=validation outcome=INVALID
         profile=peppol-bis-billing-3@2026.5 ruleset=eu.peppol.bis3:invoice:2026.5 rules=com.helger.phive.rules:phive-rules-peppol:4.7.3 delivery-proof=LOCAL_ROUTE verdict=INVALID errors=1 warnings=0
         rule BR-CO-15 [ERROR] at /:Invoice[1]
         observations: as4Receipt=NOT_RUN businessAcceptance=NOT_RUN
```

`contract` is whether the scenario's expectations held. `observed` is how far the route actually got.
A negative scenario passes its contract when the route stops where it is expected to stop.

The same fields appear in `route-summary.json` and `route-summary.txt`, and as `<property>` elements
on each JUnit test case (`stoppedAtStage`, `profile`, `rulesetId`, `ruleIds`, `as4Receipt`,
`businessAcceptance`, and so on).

Reports contain identifiers, digests, rule IDs, and locations only. Rule messages are not copied
because they can quote invoice values. Invoice XML, Base64 payloads, keys, and passwords never appear.
XSD errors are reported as `XSD:<cvc-key>`.

## Errors

| Situation | Result | Exit code |
|---|---|---:|
| Profile or release not registered | Rejected by `validate` and `run` before anything starts. The error lists the registered keys. | 2 |
| Missing or unreadable `document` | Rejected before anything starts | 2 |
| Rule set registered but unavailable or failing at runtime | `ERROR`, laboratory infrastructure failure | 3 |
| Document breaks a rule | Outcome `INVALID`, with rule IDs | 0 if expected, otherwise 1 |
| CustomizationID, ProfileID, or root does not match the selection | Outcome `PROFILE_MISMATCH` (`LAB-PROFILE-*`) | 0 if expected, otherwise 1 |

## What this is not

This is local evidence for development and CI. It is not conformance, certification, or
accreditation. The [OpenPeppol Testbed](https://peppol.org/tools-support/testbed/) remains the
authoritative path for that. "Local route" means delivery between loopback fixtures with a per-run
PKI, not the Peppol network.

## Adding a profile

1. Add a `BillingProfile` entry to `BillingProfiles` with the exact release, rule-set VESID,
   identifiers, effective date, and `DeliveryProof`. Start with `VALIDATION_ONLY`.
2. Add a valid and an invalid synthetic document under
   `peppol-lab-validation/src/main/resources/peppol-lab/documents/v0.1/`. Use no real participant
   data.
3. Add scenarios for both documents and list them in `BuiltinCatalog`.
4. Promote the profile to `LOCAL_ROUTE` only after a route scenario delivers it through the fixtures.
