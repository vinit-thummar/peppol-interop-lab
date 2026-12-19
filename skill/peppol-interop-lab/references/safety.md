# Certificates, secrets, and production

## Certificates and passwords

- Use only **OpenPeppol TEST** Access Point or SMP certificates. If the certificate's issuer is not a
  Peppol `... TEST CA`, stop and tell the user.
- Do **not** open, `cat`, `base64`, copy, or summarise keystores (`.p12`, `.pfx`, `.jks`), private
  keys, password files, or tokens. Refer to them in configuration as `file:/absolute/path` or
  `env:NAME` only.
- Never ask the user to paste a password into the chat. If a password file is needed, give them
  this command to run **in their own terminal**. It reads the password without echoing it:

  ```bash
  mkdir -p ~/.peppol-lab && chmod 700 ~/.peppol-lab \
    && read -rs "PW?Keystore password: " \
    && printf '%s' "$PW" > ~/.peppol-lab/test-ap.password && unset PW \
    && chmod 600 ~/.peppol-lab/test-ap.password && echo saved
  ```

  That `read` syntax is for zsh (the macOS default). In bash, use `read -rsp "Keystore password: " PW`.
- Suggest `chmod 600` on the keystore if it is readable by other users.
- To inspect a certificate, only public data is needed. The user can run
  `openssl pkcs12 -in test-ap.p12 -nokeys -clcerts | openssl x509 -noout -subject -issuer -enddate`.
  It asks for the password on their terminal.

## Production

- The CLI refuses known production Peppol hosts (production SML, SMP, and directory domains) unless
  `--allow-production` is given. Do not add it on your own. Only add it when the user explicitly
  asks in this conversation, after you state the exact host. Even then, prefer a test SMP or AP.
- Never send to a production Access Point with a test certificate, or the other way round.

## Data

- Invoices can contain personal and commercial data. Keep them on the user's machine. Do not send
  them to any web service or tool, and do not quote their contents. Quote rule IDs, locations, and
  messages only.
- Reports can contain participant identifiers and endpoint URLs. Mention this before the user
  shares a report publicly.
