# Command reference

`peppol-lab` means `java -jar <path>/peppol-lab-<version>.jar`.

| Command | Purpose |
|---|---|
| `peppol-lab --version` | Print the version. |
| `peppol-lab list` | List the bundled scenario contracts with their required capabilities. |
| `peppol-lab validate <file.yaml>...` | Check scenario YAML against the schema without running it. Prints `VALID <name>` per file. |
| `peppol-lab run [options] [file.yaml...]` | Run the given scenarios, or every bundled scenario when none is given. |
| `peppol-lab doctor [options]` | Read-only preflight of the configured targets: endpoints reachable, secret references readable, AS4 key material and certificates valid. Values are never printed. |
| `peppol-lab init --directory <dir> [--force]` | Write a starter `peppol-lab.yml` and `example-scenario.yml`. |

Options for `run` and `doctor`:

| Option | Meaning |
|---|---|
| `-c, --config <file>` | Target configuration. Without it, the built-in fixture targets are used (`document-validator`, `smp-fixture`, `dns-fixture`, `as4-fixture`). |
| `-o, --output <dir>` | Report directory (`run` only). Default `reports`. |
| `--no-fixtures` | Do not start the loopback SMP, DNS, and AS4 fixtures. Use this when every target is a real system. |
| `--allow-production` | Lift the block on known production Peppol hosts. Only on the user's explicit request. |

Running a bundled scenario by name is not supported. Pass the YAML file from this skill's
`scenarios/` directory instead.

## Exit codes

| Code | Meaning |
|---:|---|
| 0 | All applicable scenarios passed |
| 1 | One or more contract expectations failed |
| 2 | Invalid CLI input, configuration, or scenario |
| 3 | Laboratory infrastructure failure |

## Reports

| File | Content |
|---|---|
| `results.json` | Every scenario and step: status, outcome, failures, validation findings (rule ID, severity, location), evidence, and non-secret outputs. Values that end in `base64` or name a password, secret, or private key are withheld. |
| `junit.xml` | One test case per scenario, for CI. |
| `route-summary.txt` / `.json` | Per route: `contract=`, `observed=`, the hop where it stopped, and observations such as `as4Receipt`, `receiverCorrelation`, `mls` (when a step observed a Message Level Status), and `businessAcceptance`. |
| `pki/` | Public certificates of the per-run fixture CA, plus an untrusted CA used by the negative AS4 scenario. No private keys. |

Reports can contain participant identifiers and endpoint URLs. They never contain the invoice XML.

## Console line format

```text
PASSED   invoice-bis-billing-rule-violation
         contract=PASSED observed=STOPPED stopped-at=validate-invoice stage=validation outcome=INVALID
         profile=peppol-bis-billing-3@2026.5 ruleset=eu.peppol.bis3:invoice:2026.5 ... errors=1 warnings=0
         rule BR-CO-15 [ERROR] at /:Invoice[1]
```

`contract=PASSED` with `observed=STOPPED` means the scenario expected the route to stop there.
A scenario that expects `SUCCESS` and gets another outcome prints
`FAILED <name> — Step '<id>' failed: expected outcome SUCCESS but was <OUTCOME>`.
