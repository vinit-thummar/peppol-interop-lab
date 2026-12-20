# Peppol Interop Lab

Vendor-neutral, executable Peppol interoperability preflight scenarios for local development and CI.

Peppol Interop Lab is not an Access Point, SMP server, accreditation suite, or replacement for the
[OpenPeppol Testbed](https://peppol.org/tools-support/testbed/). It provides deterministic contracts,
controlled failures, and portable evidence before an implementation is tested on the official network.

The initial specification baseline is:

- Peppol SMP 1.4.0
- Peppol AS4 Profile 2.0.3
- Peppol Business Message Envelope (SBDH) 2.0.2

See the [official eDelivery specification catalogue](https://docs.peppol.eu/edelivery/).

## Current capabilities

- Versioned YAML scenario contract and machine-readable JSON Schema.
- `init`, `doctor`, `validate`, `list`, and `run` CLI commands.
- Public Java adapter SPI discovered through `ServiceLoader`.
- Standard SMP HTTP, direct phase4 AS4, and phoss control-plane adapters.
- Safe dataflow between scenario steps through validated structured-output references.
- Loopback-only deterministic SMP, DNS, and phase4 AS4 fixtures.
- Six deterministic SMP contracts covering discovery, identifier encoding, missing resources,
  endpoint metadata, and malformed metadata.
- Seven AS4 contracts covering delivery, receiver-observed routing identifiers, trust rejection,
  payload integrity, duplicate identifiers, and controlled peer failure.
- Bounded SMP, DNS, and AS4 timeout/resilience scenarios.
- A chained Route Proof that discovers the SMP through DNS and delivers to the AS4 endpoint and
  receiver certificate published by that SMP.
- Hop-specific Route Proof failures for DNS absence, missing participants, malformed SMP metadata,
  and a failing discovered AS4 endpoint.
- Versioned invoice and credit note validation against an explicitly selected Peppol profile and
  release (BIS Billing 3 `2026.5` and `2026.11`, PINT SG `1.4.1`, PINT AE `2026.5` and `2026.11`, PINT A-NZ `1.1.3`, PINT JP `1.1.3`, PINT MY `1.3.1`, PINT OM `1.0.1`) using the published XSD and
  Schematron through PHIVE.
- An invoice-aware Route Proof: the validated invoice's identifiers drive DNS discovery and the SMP
  capability check, and the same invoice is delivered in a Peppol SBDH and correlated with what the
  receiver observed.
- A local, opt-in route through real phoss SMP and phoss AP products, which confirms through phoss
  AP's own API that it received the same invoice (bring your own OpenPeppol TEST certificate).
- Console, JSON, and JUnit XML results with stable exit codes.
- Production-domain guard and environment/file-only secret references.

The direct AS4 adapter uses phase4 to sign and encrypt Peppol-profiled user messages. Its loopback
peer decrypts and verifies the message, records the recovered payload, and returns a signed receipt.
The sender rejects receipts whose cryptographic references are invalid or whose `RefToMessageId`
does not match the transmitted message. The bundled AS4 contracts also verify that a reused
`MessageId` produces an explicit ebMS duplicate error and cannot replace the originally accepted
payload. A controlled in-transit bit flip after signing and encryption also verifies that altered
ciphertext is rejected before delivery, while a separate ephemeral CA proves that an untrusted
sender certificate cannot reach payload processing. These are deterministic preflight contracts,
not a claim of OpenPeppol conformance or accreditation.

## Invoice quickstart

One command answers three questions about an invoice:

1. Does it pass the selected Peppol billing rules?
2. Does the receiver's SMP advertise the needed document and process?
3. Can the Access Point deliver it through the SMP-discovered endpoint and certificate, with the
   receipt correlated to what the receiver observed?

Build once, then run a passing route and a failing route from the packaged JAR:

```bash
mvn -B -ntp clean verify
SCENARIOS=peppol-lab-cli/src/main/resources/scenarios/v0.1

# Passes: valid BIS invoice -> DNS -> SMP capability -> AS4 -> correlated receipt (exit 0)
java -jar peppol-lab-cli/target/peppol-lab.jar run $SCENARIOS/invoice-bis-billing-route.yaml

# Stops before DNS or AS4: the invoice breaks BR-CO-15. The scenario expects this, so it passes
# (exit 0) and reports where the route stopped.
java -jar peppol-lab-cli/target/peppol-lab.jar run $SCENARIOS/invoice-bis-billing-rule-violation.yaml
```

```text
PASSED   invoice-bis-billing-route
         contract=PASSED observed=ROUTE_COMPLETED
         profile=peppol-bis-billing-3@2026.5 ruleset=eu.peppol.bis3:invoice:2026.5 rules=com.helger.phive.rules:phive-rules-peppol:4.7.3 delivery-proof=LOCAL_ROUTE verdict=SUCCESS errors=0 warnings=0
         observations: as4Receipt=RECEIVED receiptMessageId=…@phase4 receiverCorrelation=VERIFIED sbdhInstanceIdentifier=… businessAcceptance=NOT_OBSERVED

PASSED   invoice-bis-billing-rule-violation
         contract=PASSED observed=STOPPED stopped-at=validate-invoice stage=validation outcome=INVALID
         profile=peppol-bis-billing-3@2026.5 ruleset=eu.peppol.bis3:invoice:2026.5 rules=com.helger.phive.rules:phive-rules-peppol:4.7.3 delivery-proof=LOCAL_ROUTE verdict=INVALID errors=1 warnings=0
         rule BR-CO-15 [ERROR] at /:Invoice[1]
         observations: as4Receipt=NOT_RUN businessAcceptance=NOT_RUN
```

To validate your own invoice, save this as `validate-my-invoice.yml`. A plain `document` path
resolves from the current directory.

```yaml
apiVersion: peppol-interop-lab/v1alpha1
kind: Scenario
metadata:
  name: validate-my-invoice
  description: Validates my invoice against Peppol BIS Billing 3.0 release 2026.5
  tags: [document-validation]
specifications: { smp: "1.4.0", as4: "2.0.3", sbdh: "2.0.2" }
requires: [DOCUMENT_VALIDATION]
steps:
  - id: validate-invoice
    target: document-validator
    action: document.validate
    with:
      profile: peppol-bis-billing-3
      release: "2026.5"
      document: my-invoice.xml
    expect:
      outcome: SUCCESS
```

```bash
java -jar peppol-lab-cli/target/peppol-lab.jar run validate-my-invoice.yml
```

A valid invoice exits 0. A rule violation exits 1 and lists the rule IDs and locations. An
unregistered profile or release exits 2 before anything runs.

### Support matrix

| Profile | Release | Rule set | Document | Test mode |
|---|---|---|---|---|
| Peppol BIS Billing 3.0.22 (`peppol-bis-billing-3`), in force now | `2026.5` | `eu.peppol.bis3:invoice:2026.5`, `eu.peppol.bis3:creditnote:2026.5` | UBL Invoice, UBL CreditNote | **Local route**: validation, DNS, SMP capability, AS4 delivery, receiver correlation |
| Peppol BIS Billing 3.1.0 (`peppol-bis-billing-3`), mandatory from 2027-02-22 | `2026.11` | `eu.peppol.bis3:invoice:2026.11`, `eu.peppol.bis3:creditnote:2026.11` | UBL Invoice, UBL CreditNote | **Local route** |
| Peppol PINT Singapore (`peppol-pint-sg-billing`) | `1.4.1` | `org.peppol.pint.sg:invoice:1.4.1`, `org.peppol.pint.sg:creditnote:1.4.1` | UBL Invoice, UBL CreditNote | **Validation only** |
| Peppol PINT AE 1.0.4 (`peppol-pint-ae-billing`), UAE | `2026.5` | `org.peppol.pint.ae:invoice:2026.5`, `org.peppol.pint.ae:creditnote:2026.5` | UBL Invoice, UBL CreditNote | **Validation only** |
| Peppol PINT AE 1.0.5 (`peppol-pint-ae-billing`), UAE | `2026.11` | `org.peppol.pint.ae:invoice:2026.11`, `org.peppol.pint.ae:creditnote:2026.11` | UBL Invoice, UBL CreditNote | **Validation only** |
| Peppol PINT A-NZ (`peppol-pint-aunz-billing`), Australia and New Zealand | `1.1.3` | `org.peppol.pint.aunz:invoice:1.1.3`, `org.peppol.pint.aunz:creditnote:1.1.3` | UBL Invoice, UBL CreditNote | **Validation only** |
| Peppol PINT JP (`peppol-pint-jp-billing`), Japan | `1.1.3` | `org.peppol.pint.jp:invoice:1.1.3`, `org.peppol.pint.jp:credit-note:1.1.3` | UBL Invoice, UBL CreditNote | **Validation only** |
| Peppol PINT MY (`peppol-pint-my-billing`), Malaysia | `1.3.1` | `org.peppol.pint.my:invoice:1.3.1`, `org.peppol.pint.my:creditnote:1.3.1` | UBL Invoice, UBL CreditNote | **Validation only** |
| Peppol PINT OM (`peppol-pint-om-billing`), Oman | `1.0.1` | `org.peppol.pint.om:invoice:1.0.1`, `org.peppol.pint.om:creditnote:1.0.1` | UBL Invoice, UBL CreditNote | **Validation only** |

Rules come from `phive-rules` 4.7.3 (PHIVE 12.3.2), the versions phase4 4.9.3 is built against.
To check readiness for the next release, select `release: "2026.11"`. The document kind comes from
the root element (`Invoice` or `CreditNote`), and each kind is checked with its own official rule
set. Other documents (such as self-billing), other jurisdictions, and other releases are not registered yet. The bundled
scenarios also cover:

- one invoice that passes 2026.5 and fails 2026.11 (`PEPPOL-COMMON-R040`);

- an SG invoice that breaks `BR-108-GST-SG`;
- a profile mismatch;
- a receiver whose SMP lacks the billing process, which stops at the SMP with `CAPABILITY_MISSING`;
- a receiver whose SMP lacks the invoice document, which stops at the SMP with HTTP 404;
- a full credit note route, a credit note that breaks `BR-CO-15`, a credit note sent to a receiver
  that publishes only invoices (stops at the SMP), and a valid SG credit note;
- a UAE invoice valid under both PINT AE releases, a UAE credit note with a VAT law reason code, and a
  UAE invoice whose seller TRN breaks `ibr-132-ae`;
- a valid invoice and credit note for each of PINT A-NZ, JP, MY, and OM, and one invoice per
  jurisdiction that breaks a national rule: an ABN with a wrong check digit (`ibr-120`), a Japanese
  seller tax identifier without the `T` registration prefix (`aligned-ibr-jp-01`), the generic tax
  category `S` instead of a Malaysian code (`aligned-ibrp-cl-01-my`), and an Omani transaction type
  that is not a 20-character bitmap (`IBR-001-OM`).

Apart from the two full routes, nothing is sent over AS4. See [docs/validation.md](docs/validation.md) for identifiers,
outputs, error handling, and how to add a profile.

**Validation and local delivery proof are not accreditation.** "Local route" means delivery between
loopback fixtures with a per-run PKI. The rules are the published OpenPeppol artefacts, but the
[OpenPeppol Testbed](https://peppol.org/tools-support/testbed/) remains the authoritative path for
conformance and accreditation. A signed AS4 receipt proves transport receipt only, so business
acceptance is reported separately as `NOT_OBSERVED`.

## Peppol Route Proof

The `peppol-route-proof` scenario exercises one connected delivery path:

```text
DNS NAPTR -> SMP service metadata -> discovered AS4 endpoint/certificate -> signed receipt
```

The DNS adapter exports the discovered SMP URL. The SMP adapter then exports the selected endpoint,
transport profile, participant, document, process, certificate fingerprint, and receiver
certificate. The AS4 step consumes those outputs rather than a separately configured delivery
address or receiver identity. The final result correlates the transmitted message identifier,
receipt identifier, payload digest, and receiver observation.

Scenario parameters can reference only an earlier step using this non-executable syntax:

```yaml
endpointUrl: ${steps.retrieve-metadata.outputs.endpointUrl}
receiverCertificateBase64: ${steps.retrieve-metadata.outputs.receiverCertificateBase64}
```

Duplicate step IDs, malformed expressions, self-references, and forward references fail validation.
Missing runtime outputs fail the scenario as a laboratory error. Dynamically resolved HTTP targets
are checked by the production-domain guard immediately before adapter execution. Runtime-only
certificate values are withheld from the structured outputs written to reports; their SHA-256
fingerprints remain available as evidence.

## Stage two complete

The first stage-two slice adds a real loopback authoritative DNS service with NAPTR/A answers,
NXDOMAIN, SERVFAIL, delay, and timeout injection. Every fixture-backed run also creates a private
temporary CA and sender/receiver PKCS#12 identities. Private keys are deleted during cleanup;
retained evidence contains public certificates and SHA-256 fingerprints only.

The generated identities are used by phase4's in-memory WSS4J crypto implementation. The bridge
loads sender and receiver PKCS#12 identities, installs the per-run CA as the explicit trust anchor,
and erases its owned password when closed. The current AS4 slices perform a complete signed,
encrypted loopback exchange with strict receipt verification, reject untrusted senders, and exercise
duplicate detection and payload-integrity mutation with preserved ebMS error evidence. The bundled
certificate-rejection scenario uses an independently generated CA and retains only the rejected
identity's public certificates and fingerprints. See the [worldwide testing landscape](docs/landscape.md)
for how this lightweight workflow complements GITB and the official OpenPeppol Testbed.

## Stage three in progress

The phoss SMP adapter covers service-group and service-metadata lifecycles over the publisher
REST API. It checks that each resource does not already exist, creates it, reads it back, and removes
it. Resources still present after a failed scenario are deleted in dependency order: service
metadata first, then its service group. SML mutation remains disabled by default; enabling either
service-group SML flag requires the explicit `--allow-production` override.

The phoss adapter also implements the current phoss AP raw-document submission contract. It builds
the identifier-based `/api/outbound/submit/...` route, forwards supported SBDH and diagnostic query
parameters, and queries `/api/outbound/status/{sbdhInstanceID}` with optional archive lookup. Payloads
may be inline or loaded from a file; neither request payloads nor referenced API tokens are copied
into evidence. See [`examples/phoss-ap`](examples/phoss-ap/) for the credentials-required reference
flow.

Run the example against a local phoss SMP instance after setting its writable REST credentials:

```bash
export PHOSS_SMP_USERNAME='your-rest-user'
export PHOSS_SMP_PASSWORD='your-rest-password'
java -jar peppol-lab-cli/target/peppol-lab.jar run --no-fixtures \
  --config examples/phoss-smp/peppol-lab.yml \
  examples/phoss-smp/service-metadata-lifecycle.yaml
```

The example participant and document type must be dedicated to the laboratory. The example
certificate is an inert base64 laboratory marker, suitable only for metadata lifecycle testing; use
a generated or user-supplied test certificate before attempting delivery. Provisioning refuses to
overwrite existing service groups or service metadata.

### One-command phoss SMP laboratory

The repository includes a disposable phoss SMP 8.4.3 XML environment that runs both publisher
lifecycle scenarios and the invoice route through a real SMP, and keeps their evidence locally:

```bash
./examples/phoss-smp/run-local.sh
```

The launcher selects the official amd64 or arm64 phoss SMP image for the host, creates an ephemeral
response-signing key, waits for the backend-aware `/smp-ready` endpoint, runs the lab on an internal
Docker network, and then removes the containers, private key, XML data volume, and temporary password
file. The management UI is bound only to
`http://127.0.0.1:8080`; set `PHOSS_SMP_PORT` to use a different host port. Reports remain under
`examples/phoss-smp/reports/`.

The invoice route in this environment (`examples/phoss-smp/invoice-route.yaml`) puts a real SMP in
the path:

```text
validate invoice -> describe the receiving AP -> provision the capability in phoss SMP
  -> publish the receiver's NAPTR record (DNS UPDATE, as an SML does) -> discover phoss through DNS
  -> read and verify phoss's signed service metadata -> AS4 to the endpoint and certificate phoss returned
```

The lab's DNS server and receiving AS4 Access Point run as loopback fixtures inside the lab
container. Only the SMP is a separate product, which is the point of this step. The capability
check sets `requireSmpSignature: true`, so unsigned or tampered metadata stops the route
(`SMP_SIGNATURE_MISSING` or `SMP_SIGNATURE_INVALID`). A second scenario,
`invoice-untrusted-signer.yaml`, pins a signer fingerprint phoss does not have and must stop at the
SMP with `SMP_SIGNATURE_UNTRUSTED`, with no AS4 send. The phoss records and the published NAPTR
record are removed after each scenario.

This disposable environment uses phoss SMP's documented initial administrator account solely on
the isolated local network. It must never be exposed or reused as a production deployment.

### Real receiving Access Point: phoss AP (local, opt-in)

`examples/phoss-ap-route/` replaces the last fixture with a real product. phoss AP 0.15.1, backed by
PostgreSQL, receives the document, so the route runs through two real products. It runs two
scenarios, one with a BIS Billing 3 invoice (`invoice-route.yaml`) and one with a BIS Billing 3
credit note (`credit-note-route.yaml`), each like this:

```text
validate invoice -> describe phoss AP (its /as4 endpoint and certificate) -> provision phoss SMP
  -> publish NAPTR -> discover phoss SMP through DNS -> verify its signed metadata
  -> AS4 to phoss AP with the endpoint and certificate phoss SMP returned
  -> confirm through phoss AP's inbound status API and its forwarded file that phoss AP received the
     same SBDH, sender, receiver, document type, process, and business document
  -> confirm the Message Level Status (MLS) phoss AP created in answer to that message
  -> receive that MLS over AS4: phoss AP finds the lab's MLS inbox through DNS and phoss SMP,
     exactly as it would find a real C2, and the lab verifies what it answers
```

phoss AP only accepts messages signed by an OpenPeppol TEST Access Point certificate, so this
environment needs your own test identity. The laboratory never bundles one, and it is not part of
CI:

```bash
PEPPOL_AP_KEYSTORE=/path/to/your-peppol-test-ap.p12 \
PEPPOL_AP_KEYSTORE_PASSWORD_FILE=/path/to/a-file-containing-only-its-password \
./examples/phoss-ap-route/run-local.sh
```

Before anything starts, the launcher reads only the public certificates from the keystore and
refuses it (exit code 2) unless its certificate is valid and chains to the Peppol ACCESS POINT TEST CA
and Peppol Root TEST CA from the peppol-commons test truststore. A production certificate is
therefore always refused. The seat ID and country come from the certificate. The lab sends as C2
with the same identity that phoss AP receives with, so one test certificate is enough.

The keystore and its password reach the containers only as Docker secrets. The per-run phoss AP
configuration, database password, and API token live in a git-ignored, user-only `.state/` directory
that is deleted when the run ends, together with the containers and volumes. phoss AP uses
filesystem forwarding and gets outbound network access only to check the certificate's revocation
status with the Peppol TEST CA.

The lab asks for a Message Level Status (MLS) on every message (`MLS_TYPE=ALWAYS_SEND` in the
SBDH). With filesystem forwarding phoss AP cannot confirm delivery to the buyer, so the expected
code is `AB`. The lab checks the MLS twice:

- `phoss.mls.observe` reads the code phoss AP recorded and the copy of the MLS it wrote
  (`forwarding.mls-copy.*`), and checks that it is a Peppol MLS (`urn:peppol:edec:mls:1.0`)
  answering the lab's SBDH instance identifier with the same code.
- `as4.inbox.await-mls` receives the MLS itself. The MLS goes back to the sender's Access Point,
  which is the lab, so before sending the invoice the lab opens an AS4 inbox with the same test
  identity, registers it in phoss SMP for participant `0242:<seat number>` and the MLS document
  type, and publishes its NAPTR record. phoss AP then discovers the inbox through DNS and phoss SMP,
  verifies phoss SMP's signature, and sends the MLS over AS4. The inbox verifies the signature and
  checks the AS4 action and service, the SBDH document type, and that the MLS answers the invoice.
  The report shows `mls=AB mlsObservedBy=receive-mls mlsTransmission=received`.

phoss AP in test mode looks participants up in the Peppol TEST SML zone
(`participant.sml.test.tech.peppol.org`) and cannot be told to use another zone. Inside this
environment the lab's DNS fixture therefore mirrors that zone, and phoss AP's Peppol DNS lookups go
only to the lab container (`peppol.dns.servers`, a fixed address on the internal laboratory network).
The mirror answers only names the lab published in this run and NXDOMAIN for everything else, so
the MLS can never be routed to a real Access Point. Publishing into the mirror needs the target
option `mirrorPeppolTestZone: "true"`; the production zone is never allowed. phoss AP verifies the
SMP signature against the public certificate of the lab's own phoss SMP key, generated per run. Nothing is published on a host
port. Reports go to `examples/phoss-ap-route/reports/`. If the run fails, phoss AP's log is saved
there as well; it can contain identifiers, so do not share it publicly.

## Stage four foundation: connected route evidence

The first stage-four slice adds structured adapter outputs and deterministic step-to-step dataflow.
The bundled Route Proof now performs a real local DNS-to-SMP-to-AS4 traversal, with the SMP fixture
publishing its runtime AS4 port and per-run receiver certificate. Future slices will add hop-specific
negative route contracts and a compact route summary suitable for debugging multi-vendor deployments.

## Build and run

Requirements: Java 21+ and Maven 3.9+.

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
mvn clean verify
java -jar peppol-lab-cli/target/peppol-lab.jar list
java -jar peppol-lab-cli/target/peppol-lab.jar run
```

Before running scenarios against an implementation, inspect every configured target with the
read-only preflight:

```bash
java -jar peppol-lab-cli/target/peppol-lab.jar doctor \
  --config my-lab/peppol-lab.yml --no-fixtures
```

The doctor resolves referenced secret files and environment variables without printing or sending
their values, validates direct-AS4 key material and certificates, and checks HTTP/DNS connectivity.
Known production Peppol targets remain blocked unless `--allow-production` is supplied explicitly.

Release tags produce a versioned runnable JAR, the standalone scenario JSON Schema, and a
`SHA256SUMS` file on GitHub Releases. The same tag publishes
`ghcr.io/vinit-thummar/peppol-interop-lab:<version>` and updates `latest`. See the
[release procedure](docs/releasing.md) for the guarded tag workflow.

The built-in run starts isolated loopback fixtures on random ports and writes:

- `reports/results.json`
- `reports/junit.xml`
- `reports/route-summary.json` and `reports/route-summary.txt`
- `reports/pki/certificates.json` and public PEM certificates
- `reports/pki/untrusted/certificates.json` and rejected identity public PEM certificates

Generate editable starter files:

```bash
java -jar peppol-lab-cli/target/peppol-lab.jar init --directory my-lab
java -jar peppol-lab-cli/target/peppol-lab.jar validate my-lab/example-scenario.yml
java -jar peppol-lab-cli/target/peppol-lab.jar run \
  --config my-lab/peppol-lab.yml my-lab/example-scenario.yml
```

## Agent skill

`skill/peppol-interop-lab/` is an agent skill (`SKILL.md` plus references and scenario templates). It
lets a coding agent such as Claude Code, Codex, or Cursor install a pinned, checksum-verified
release of the CLI and run it on the user's machine, for example to validate an invoice, compare
BIS releases, or check a test SMP. The skill tells the agent never to read keystores or passwords,
never to lift the production guard on its own, and never to send invoices to outside services.

```bash
scripts/package-skill.sh 0.2.0            # zip from release tag v0.2.0, written to target/skill/
scripts/package-skill.sh --dry-run 0.2.0  # local test build from the working tree
```

The zip has `SKILL.md` at its root and contains the bundled scenarios and JSON Schema from the same
tag. It contains no JAR, keys, or binaries.

## Exit codes

| Code | Meaning |
|---:|---|
| 0 | All applicable scenarios passed |
| 1 | One or more contract expectations failed |
| 2 | Invalid CLI input, configuration, or scenario |
| 3 | Laboratory infrastructure failure |

Unsupported adapter capabilities are reported as `SKIPPED`; they are never counted as passes.

## Safe target configuration

```yaml
targets:
  local-smp:
    adapter: standard-smp
    baseUrl: http://127.0.0.1:8080
  direct-as4:
    adapter: direct-as4
    baseUrl: http://127.0.0.1:8081
    options:
      senderKeyStore: file:/mounted/sender.p12
      senderKeyPassword: env:AS4_KEY_PASSWORD
      senderKeyAlias: sender
      trustCertificate: file:/mounted/ca.pem
      receiverCertificate: file:/mounted/receiver.pem
  phoss-smp:
    adapter: phoss
    baseUrl: http://127.0.0.1:8080
    options:
      publisherApi: "true"
      username: env:PHOSS_SMP_USERNAME
      password: env:PHOSS_SMP_PASSWORD
  phoss-ap:
    adapter: phoss
    baseUrl: http://127.0.0.1:8090
    options:
      apApi: "true"
      authHeader: X-Token
      authValue: env:PHOSS_AP_TOKEN
```

Passwords and tokens must use `env:NAME` or `file:/mounted/path` references. Production Peppol
domains are blocked unless `--allow-production` is supplied explicitly.

## Project structure

- `peppol-lab-api`: stable scenario and adapter contracts.
- `peppol-lab-core`: loading, validation, execution, safety, fixtures, and reports.
- `peppol-lab-validation`: billing-profile registry, PHIVE document validation, and synthetic
  invoices.
- `peppol-lab-adapters`: DNS, standard SMP (with capability checks), phase4-profiled AS4 with SBDH
  invoice delivery, and phoss adapters.
- `peppol-lab-cli`: CLI, bundled scenario pack, JSON Schema, and runnable JAR.

The project is independent and vendor-neutral. phax components are the first reference integration,
not a special case in the scenario model.

## License and trademark notice

Licensed under Apache License 2.0. Peppol is a trademark of OpenPeppol AISBL. This independent project
is not endorsed or certified by OpenPeppol AISBL or Philip Helger/phax.
