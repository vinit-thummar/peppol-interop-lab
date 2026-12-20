# Writing scenarios

A scenario is YAML that follows `scenario-v1alpha1.schema.json`, which ships next to this file.
Run `peppol-lab validate` on it before `run`.

```yaml
apiVersion: peppol-interop-lab/v1alpha1
kind: Scenario
metadata:
  name: lower-case-with-dashes
  description: One sentence on what is checked
  tags: [invoice]               # add route-proof to stop at the first non-SUCCESS hop
specifications: { smp: "1.4.0", as4: "2.0.3", sbdh: "2.0.2" }
requires: [DOCUMENT_VALIDATION] # capabilities the targets must offer, or the scenario is SKIPPED
steps:
  - id: step-id
    target: <target name from the configuration>
    action: <action>
    with: { ... }               # parameters; timeoutMs sets the step deadline (default 10000)
    expect:
      status: 200               # HTTP status, when the step makes an HTTP call
      outcome: SUCCESS
      contains: [text]          # each must appear in the step's result body
      notContains: [text]
      maxDurationMs: 5000
```

A string parameter can use an earlier step's output: `${steps.<id>.outputs.<name>}`.

With the `route-proof` tag, the first step whose outcome is not `SUCCESS` ends the route. Later
steps are reported as `NOT_RUN`, never executed. A negative route sets that step's `expect` to the
outcome it should stop with.

## Targets and actions

| Adapter (`adapter:` in configuration) | Actions |
|---|---|
| `document-validation` (base URL `embedded:phive`) | `document.validate` |
| `standard-smp` | `smp.get` |
| `dns` | `dns.lookup`, `dns.naptr.publish` (lab DNS fixture only) |
| `direct-as4` | `as4.send`, `as4.receiver.describe` |
| `phoss` | `smp.service-group.put/get/delete`, `smp.service-metadata.put/get/delete` (phoss SMP), `phoss.submit`, `phoss.status`, `phoss.inbound.observe`, `phoss.mls.observe` (phoss AP) |
| `as4-inbox` | `as4.inbox.open` (start the lab's AS4 receiver and describe it for SMP registration), `as4.inbox.await-mls` (wait for an MLS answering an SBDH instance identifier) |

### `document.validate`

| Parameter | Value |
|---|---|
| `profile` | `peppol-bis-billing-3`, `peppol-pint-sg-billing`, `peppol-pint-ae-billing`, `peppol-pint-aunz-billing`, `peppol-pint-jp-billing`, `peppol-pint-my-billing`, or `peppol-pint-om-billing` |
| `release` | `"2026.5"` or `"2026.11"` for BIS and PINT AE, `"1.4.1"` for PINT SG, `"1.1.3"` for A-NZ and JP, `"1.3.1"` for MY, `"1.0.1"` for OM (quote it) |
| `document` | Relative path, `file:/absolute.xml`, or `bundled:<name>.xml` |

The root element (`Invoice` or `CreditNote`) selects the rule set within the release.

Outcomes: `SUCCESS`, `INVALID` (rules failed), `PROFILE_MISMATCH` (wrong CustomizationID or
ProfileID for the profile; no rules ran). DOCTYPEs and external entities are refused, and the size
limit is 16 MB.

Outputs used by later steps: `documentTypeScheme`, `documentTypeValue`, `documentTypeIdentifier`,
`processScheme`, `processValue`, `processIdentifier`, `receiverParticipantScheme`,
`receiverParticipantValue`, `receiverParticipantIdentifier`, the same set for `sender`, `countryC1`,
`documentSha256`.

### `smp.get`

| Parameter | Value |
|---|---|
| `participantScheme`, `participantValue` | e.g. `iso6523-actorid-upis`, `0088:1234567890128` |
| `documentScheme`, `documentValue` | Omit both to read the service group instead of service metadata |
| `requireProcessScheme`, `requireProcessValue` | Process the document must be published for |
| `requireTransportProfile` | e.g. `peppol-transport-as4-v2_0` |
| `requireSmpSignature` | `true` to fail on unsigned metadata |
| `smpSignerCertificateSha256` | Pin the SMP signing certificate |
| `baseUrl` | Override the target URL, e.g. with the SMP found by DNS |

Outputs include `endpointUrl`, `receiverCertificateBase64` (withheld from reports),
`smpSignature`, and `smpSignerCertificateSha256`.

### `dns.lookup`

Parameters: `participantScheme`, `participantValue`, `smlZone`, `type: NAPTR`, optional `tcp: true`.
Outcomes: `SUCCESS` (output `smpBaseUrl`), `NXDOMAIN`, `SERVFAIL`, `TIMEOUT`, `DNS_ERROR`.

## Target configuration

```yaml
targets:
  my-test-smp:
    adapter: standard-smp
    baseUrl: https://smp.test.example.com
  my-ap:
    adapter: direct-as4
    baseUrl: https://ap.test.example.com/as4
    options:
      senderKeyStore: file:/absolute/path/test-ap.p12        # never read it yourself
      senderKeyPassword: file:/absolute/path/test-ap.password # created by the user
      senderKeyAlias: env:PEPPOL_AP_KEY_ALIAS
      trustCertificate: file:/absolute/path/peppol-test-ap-ca.pem
      senderPartyId: env:PEPPOL_AP_SEAT_ID
```

Secrets are only ever `file:` or `env:` references. See `safety.md`.
