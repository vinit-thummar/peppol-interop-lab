---
name: peppol-interop-lab
description: >-
  Runs Peppol Interop Lab {{LAB_VERSION}}, an open-source Java CLI, on the user's machine to validate
  e-invoices against pinned Peppol BIS Billing 3 and PINT (SG, AE, A-NZ, JP, MY, OM) rules and to run versioned SMP, DNS
  (SML), and AS4 interoperability preflight scenarios with local fixtures. Use it when the user wants
  to check a UBL invoice against Peppol rules, compare two BIS Billing releases, test the route
  DNS -> SMP -> AS4 before going live, check what their own test SMP publishes, or understand a
  Peppol Interop Lab report. Requires Java 21 or later. Everything runs locally; nothing is sent to
  a third-party service.
---

# Peppol Interop Lab

Peppol Interop Lab (Apache-2.0, https://github.com/vinit-thummar/peppol-interop-lab) is a
vendor-neutral command-line tool. It runs YAML **scenarios**, which are steps with explicit
expectations, against local fixtures or against the user's own test infrastructure, and it writes
console, JSON, and JUnit XML results with stable exit codes.

It is a **preflight** tool. A pass is never a claim of OpenPeppol conformance, testbed completion,
or accreditation. Never describe results that way.

## Safety rules (always follow)

1. **Never open, print, copy, upload, or summarise private key material.** This covers `.p12`,
   `.pfx`, `.jks`, `.key`, and `.pem` files with private keys, and keystore passwords, API tokens,
   and password files. Configuration refers to them only as `file:/absolute/path` or `env:NAME`. If
   a password file must exist, ask the user to create it themselves (see `references/safety.md`).
   Never ask them to paste a password or token into the chat.
2. **Never add `--allow-production`** unless the user explicitly asks for it in this conversation
   and you have repeated back the production host it will reach. Never use a production Peppol
   certificate. Use only OpenPeppol TEST certificates.
3. **Run everything locally.** Do not send invoices, reports, participant identifiers, or
   certificates to any web service, tool, or API. Do not paste invoice contents into your reply;
   quote only rule IDs, locations, and messages from the report.
4. **Ask before the first download or build** (see Install) and say what will be downloaded.
5. Keep generated reports inside the user's working directory. Remind the user that reports can
   contain participant identifiers before they share them.

## Install (once per machine)

Check the requirements first:

```bash
java -version          # must be 21 or later
```

If Java 21+ is missing, tell the user and stop. Do not install a JDK without asking.

Then, after the user agrees, install the pinned release **{{LAB_VERSION}}** in a cache directory
and verify its checksum. Stop if the check fails.

```bash
LAB_VERSION={{LAB_VERSION}}
LAB_HOME="${XDG_CACHE_HOME:-$HOME/.cache}/peppol-interop-lab/$LAB_VERSION"
mkdir -p "$LAB_HOME" && cd "$LAB_HOME"
base="https://github.com/vinit-thummar/peppol-interop-lab/releases/download/v$LAB_VERSION"
curl -fsSLO "$base/peppol-lab-$LAB_VERSION.jar"
curl -fsSLO "$base/SHA256SUMS"
grep " peppol-lab-$LAB_VERSION.jar\$" SHA256SUMS | shasum -a 256 -c -   # Linux: sha256sum -c -
cd - >/dev/null
alias peppol-lab="java -jar \"$LAB_HOME/peppol-lab-$LAB_VERSION.jar\""
peppol-lab --version
```

Shell aliases do not persist between separate commands in every agent. If yours does not keep
them, call `java -jar "$LAB_HOME/peppol-lab-$LAB_VERSION.jar"` directly each time. The examples below
write `peppol-lab` for short.

Alternatives, if the user prefers them:

- **Container:** `docker run --rm --user "$(id -u):$(id -g)" -v "$PWD:/work" -w /work ghcr.io/vinit-thummar/peppol-interop-lab:{{LAB_VERSION}} <command>`
- **From source:** `git clone --depth 1 --branch v{{LAB_VERSION}} https://github.com/vinit-thummar/peppol-interop-lab`
  then `mvn -B -ntp -Drevision={{LAB_VERSION}} clean verify` (Maven 3.9+). The JAR is
  `peppol-lab-cli/target/peppol-lab.jar`.

## What to do for common requests

Scenario files referred to below ship with this skill. `<skill>` is the directory that contains
this `SKILL.md`.

### "Check my invoice or credit note against Peppol rules"

1. Ask which profile and release, unless the user already said. The supported ones are:
   - `peppol-bis-billing-3` release `2026.5`: BIS Billing 3.0.22, in force now.
   - `peppol-bis-billing-3` release `2026.11`: BIS Billing 3.1.0, mandatory from 2027-02-22.
   - `peppol-pint-sg-billing` release `1.4.1`: PINT Singapore.
   - `peppol-pint-ae-billing` releases `2026.5` (1.0.4) and `2026.11` (1.0.5): PINT AE, United Arab
     Emirates. UAE documents need, among others, a 15-digit TRN ending in `03`, an 8-digit
     transaction-type flag string in `cbc:ProfileExecutionID`, and AED line amounts; the bundled
     `pint-ae` scenarios show a passing example.
   - `peppol-pint-aunz-billing` `1.1.3` (Australia and New Zealand), `peppol-pint-jp-billing`
     `1.1.3` (Japan), `peppol-pint-my-billing` `1.3.1` (Malaysia), `peppol-pint-om-billing` `1.0.1`
     (Oman). Each has a bundled valid invoice and credit note (`pint-<code>` scenarios) to start
     from. Oman needs the most: a 20-character transaction-type bitmap in the type code's `name`,
     a version 5 UUID, issue time, item classification codes, and line VAT amounts.

   Each one covers UBL **invoices and credit notes**; the root element decides which rule set runs.
   There is no "latest" and no guessing. Other documents (self-billing, orders, Invoice Response)
   are not supported yet. Say so rather than forcing them through.
2. Copy `<skill>/templates/validate-invoice.yaml` to the user's working directory, then set
   `profile`, `release`, and `document`. `document` is the invoice path relative to the working
   directory, or `file:/absolute/path.xml`.
3. Run `peppol-lab validate validate-invoice.yaml`, then
   `peppol-lab run --output reports validate-invoice.yaml`.
4. Report the result. Exit `0` means the invoice is valid. Exit `1` means the rules failed: list
   each rule ID, severity, and location from the console output or `reports/results.json`. Outcome
   `PROFILE_MISMATCH` means the invoice's `CustomizationID` or `ProfileID` does not belong to the
   selected profile, so no rules ran.

### "Is my invoice ready for the next BIS release?"

Use `<skill>/templates/compare-releases.yaml`. It validates the same invoice under `2026.5` and
`2026.11`. Each step expects `SUCCESS`, so a failing step shows exactly which release rejects it and
why. As an example, the bundled `invoice-bis-billing-release-difference` scenario shows a 12-digit GLN
that passes 2026.5 and fails 2026.11 on `PEPPOL-COMMON-R040`.

### "Show me the Peppol route" / "run the preflight suite"

- Run all bundled contracts with local fixtures: `peppol-lab run --output reports`.
- Run one of them: `peppol-lab run --output reports <skill>/scenarios/<name>.yaml`.
- See what exists: `peppol-lab list`. A useful starting point is
  `invoice-bis-billing-route.yaml`. It validates a synthetic invoice, discovers the receiver
  through a local DNS (SML) fixture and SMP fixture, checks the advertised capability, delivers the
  invoice in an SBDH over signed and encrypted AS4, and correlates what the receiver got.

These use synthetic data and loopback fixtures only. No network access or certificate is needed.

### "Check what my test SMP publishes"

Use `<skill>/templates/smp-capability-check.yaml` with `<skill>/templates/peppol-lab.yml`. Fill in the
user's **test** SMP URL, participant, document type, and process. Then:

```bash
peppol-lab doctor --config peppol-lab.yml --no-fixtures
peppol-lab run --config peppol-lab.yml --no-fixtures --output reports smp-capability-check.yaml
```

A failed check reports a specific outcome:
- `CAPABILITY_MISSING`: the document type is published, but not with the required process or
  transport profile.
- `SMP_SIGNATURE_MISSING`, `SMP_SIGNATURE_INVALID`, or `SMP_SIGNATURE_UNTRUSTED` (with
  `smpSignerCertificateSha256` set): the SMP signature check failed.
- `INVALID_METADATA`: the response is not well-formed SMP metadata.
- `HTTP_ERROR` or `TIMEOUT`: the SMP could not be reached or answered with an error, for example a
  404 for an unknown participant.

Known production Peppol hosts are blocked; follow safety rule 2.

### Their own Access Point

Sending AS4 to the user's own Access Point needs their own OpenPeppol TEST certificate. Read
`references/safety.md` first, and follow its rules for keystores and passwords exactly. The full
real-product setup (phoss SMP and phoss AP in Docker) lives in the repository under
`examples/phoss-ap-route/`. Point the user to it rather than recreating it.

## Reading results

Exit codes: `0` all scenarios passed, `1` a contract expectation failed, `2` invalid CLI input,
configuration, or scenario, `3` lab infrastructure failure (for example, Docker or the network is
not reachable).

A route scenario prints `contract=` (did the observed behaviour match what the scenario expected)
and `observed=` (`ROUTE_COMPLETED`, or `STOPPED stopped-at=<step> stage=<hop> outcome=<OUTCOME>`).
A negative scenario that stops where it should is a **pass**. `SKIPPED` means the target does not
support that capability. It is never a pass. `businessAcceptance=NOT_OBSERVED` is expected: the
lab does not yet observe a buyer's Invoice Response. `mls=AB` (or `AP`/`RE`), when present, is the
receiving Access Point's Message Level Status about the message, not the buyer's acceptance.

A JDK log line `WARNING: The input bytes to the digest operation are null` can appear during SMP
and AS4 steps. It is harmless. Judge the run only by the result lines and the exit code.

Reports are written to `--output` (default `reports/`): `results.json`, `junit.xml`,
`route-summary.txt` and `route-summary.json`, and `pki/` with only the public certificates of the
per-run fixture CA.

More detail: `references/cli.md` (commands and reports), `references/scenarios.md` (writing
scenarios, actions, outputs), and `references/safety.md` (certificates and production).
