#!/usr/bin/env bash
# Runs the invoice route through a real phoss SMP and a real phoss AP on this machine.
#
#   PEPPOL_AP_KEYSTORE=/path/to/your-peppol-test-ap.p12 \
#   PEPPOL_AP_KEYSTORE_PASSWORD_FILE=/path/to/its-password-file \
#   ./examples/phoss-ap-route/run-local.sh
#
# Bring your own OpenPeppol TEST Access Point certificate. The keystore is refused unless its
# certificate chains to the Peppol Root TEST CA that ships with peppol-commons, so a production
# certificate can never be used here. Only public certificates are read on the host; the keystore
# and its password reach the containers as Docker secrets and are never copied, logged, or reported.
set -euo pipefail

script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
state_dir="$script_dir/.state"
compose_file="$script_dir/compose.yml"

fail() {
  local code=$1
  shift
  printf '%s\n' "$*" >&2
  exit "$code"
}

[[ -n "${PEPPOL_AP_KEYSTORE:-}" ]] \
  || fail 2 "Set PEPPOL_AP_KEYSTORE to your OpenPeppol TEST Access Point keystore (.p12)."
[[ -n "${PEPPOL_AP_KEYSTORE_PASSWORD_FILE:-}" ]] \
  || fail 2 "Set PEPPOL_AP_KEYSTORE_PASSWORD_FILE to a file that contains only the keystore password."
[[ -f "$PEPPOL_AP_KEYSTORE" && -r "$PEPPOL_AP_KEYSTORE" ]] \
  || fail 2 "Cannot read the keystore named by PEPPOL_AP_KEYSTORE."
[[ -f "$PEPPOL_AP_KEYSTORE_PASSWORD_FILE" && -r "$PEPPOL_AP_KEYSTORE_PASSWORD_FILE" ]] \
  || fail 2 "Cannot read the password file named by PEPPOL_AP_KEYSTORE_PASSWORD_FILE."
PEPPOL_AP_KEYSTORE=$(cd -- "$(dirname -- "$PEPPOL_AP_KEYSTORE")" && pwd)/$(basename -- "$PEPPOL_AP_KEYSTORE")
PEPPOL_AP_KEYSTORE_PASSWORD_FILE=$(cd -- "$(dirname -- "$PEPPOL_AP_KEYSTORE_PASSWORD_FILE")" && pwd)/$(basename -- "$PEPPOL_AP_KEYSTORE_PASSWORD_FILE")
export PEPPOL_AP_KEYSTORE PEPPOL_AP_KEYSTORE_PASSWORD_FILE

for tool in openssl unzip; do
  command -v "$tool" >/dev/null 2>&1 || fail 3 "$tool is required to check the certificate."
done
if docker compose version >/dev/null 2>&1; then
  compose=(docker compose)
elif command -v docker-compose >/dev/null 2>&1; then
  compose=(docker-compose)
else
  fail 3 "Docker Compose is not installed."
fi
docker info >/dev/null 2>&1 \
  || fail 3 "Docker is not running. Start Docker Desktop or Colima, then run this command again."

case "$(uname -m)" in
  arm64 | aarch64)
    default_smp_image="phelger/phoss-smp-xml-arm64:8.4.3"
    default_ap_image="phelger/phoss-ap-arm64:0.15.1"
    ;;
  x86_64 | amd64)
    default_smp_image="phelger/phoss-smp-xml:8.4.3"
    default_ap_image="phelger/phoss-ap:0.15.1"
    ;;
  *)
    fail 2 "Unsupported host architecture: $(uname -m)"
    ;;
esac
export PHOSS_SMP_IMAGE="${PHOSS_SMP_IMAGE:-$default_smp_image}"
export PHOSS_AP_IMAGE="${PHOSS_AP_IMAGE:-$default_ap_image}"
export LAB_UID="$(id -u)"
export LAB_GID="$(id -g)"
# Placeholders until the certificate is read, so that Compose can parse the file for cleanup.
export PEPPOL_AP_KEY_ALIAS="" PEPPOL_AP_SEAT_ID=""
export PHOSS_SMP_KEYSTORE_PASSWORD="peppol-lab-$(openssl rand -hex 16)"

umask 077
mkdir -p "$state_dir" "$script_dir/reports"
chmod 700 "$state_dir"
state_files=(
  phoss-smp-password postgres-password phoss-ap-token phoss-ap.properties
  ap-certificate.pem ap-issuer.pem peppol-test-ca.pem peppol-root-test-ca.pem
  ap-test-truststore.p12 peppol-lab.jar keystore-certificates.pem
)
for file in "${state_files[@]}"; do : > "$state_dir/$file"; done

started=false
cleanup() {
  if [[ $started == true ]]; then
    "${compose[@]}" -f "$compose_file" down --volumes --remove-orphans >/dev/null 2>&1 || true
  fi
  for file in "${state_files[@]}"; do rm -f "$state_dir/$file"; done
  rm -f "$state_dir"/ca-*.pem
}
trap cleanup EXIT

# Public certificates only: -nokeys never decrypts or prints the private key.
keystore_certificates() {
  local args=(pkcs12 -in "$PEPPOL_AP_KEYSTORE" -passin "file:$PEPPOL_AP_KEYSTORE_PASSWORD_FILE" -nokeys "$@")
  openssl "${args[@]}" 2>/dev/null || openssl "${args[@]}" -legacy 2>/dev/null
}
keystore_certificates -clcerts > "$state_dir/keystore-certificates.pem" \
  || fail 2 "Cannot open the keystore. Check the keystore and its password file."
[[ $(grep -c 'BEGIN CERTIFICATE' "$state_dir/keystore-certificates.pem") -ge 1 ]] \
  || fail 2 "The keystore has no certificate with a private key."
openssl x509 -in "$state_dir/keystore-certificates.pem" -out "$state_dir/ap-certificate.pem"

alias_name=${PEPPOL_AP_KEY_ALIAS_OVERRIDE:-$(sed -n 's/^ *friendlyName: //p' "$state_dir/keystore-certificates.pem" | head -1)}
if [[ -z "$alias_name" || $(grep -c 'BEGIN CERTIFICATE' "$state_dir/keystore-certificates.pem") -ne 1 ]] \
    && [[ -z "${PEPPOL_AP_KEY_ALIAS_OVERRIDE:-}" ]]; then
  fail 2 "Cannot tell which key to use. Set PEPPOL_AP_KEY_ALIAS_OVERRIDE to the key alias."
fi

# The trust anchors come from the lab itself: the Peppol AP TEST truststore inside peppol-commons.
"${compose[@]}" -f "$compose_file" build peppol-lab
lab_image="$("${compose[@]}" -f "$compose_file" config --images | grep -- '-peppol-lab$' | head -1)"
[[ -n "$lab_image" ]] || lab_image="peppol-interop-lab-phoss-ap-peppol-lab"
container_id=$(docker create "$lab_image")
docker cp "$container_id:/opt/peppol-lab/peppol-lab.jar" "$state_dir/peppol-lab.jar" >/dev/null
docker rm "$container_id" >/dev/null
unzip -p "$state_dir/peppol-lab.jar" truststore/2025/ap-test-truststore.p12 > "$state_dir/ap-test-truststore.p12"
openssl pkcs12 -in "$state_dir/ap-test-truststore.p12" -passin pass:peppol -nokeys \
  > "$state_dir/peppol-test-ca.pem" 2>/dev/null \
  || fail 3 "Cannot read the Peppol TEST truststore from the lab image."

awk -v dir="$state_dir" '
  /BEGIN CERTIFICATE/ { n++; file = sprintf("%s/ca-%02d.pem", dir, n) }
  file != "" { print > file }
  /END CERTIFICATE/ { close(file); file = "" }
' "$state_dir/peppol-test-ca.pem"

subject_cn() { openssl x509 -in "$1" -noout -subject -nameopt multiline,utf8 | sed -n 's/^ *commonName *= //p'; }
for ca in "$state_dir"/ca-*.pem; do
  case "$(subject_cn "$ca")" in
    "PEPPOL Root TEST CA - G3") cp "$ca" "$state_dir/peppol-root-test-ca.pem" ;;
  esac
done
[[ -s "$state_dir/peppol-root-test-ca.pem" ]] || fail 3 "The Peppol Root TEST CA is missing from the truststore."

leaf_issuer=$(openssl x509 -in "$state_dir/ap-certificate.pem" -noout -issuer -nameopt RFC2253 | sed 's/^issuer=//')
for ca in "$state_dir"/ca-*.pem; do
  subject=$(openssl x509 -in "$ca" -noout -subject -nameopt RFC2253 | sed 's/^subject=//')
  if [[ "$subject" == "$leaf_issuer" && "$(subject_cn "$ca")" == "PEPPOL ACCESS POINT TEST CA"* ]]; then
    cp "$ca" "$state_dir/ap-issuer.pem"
  fi
done
[[ -s "$state_dir/ap-issuer.pem" ]] \
  || fail 2 "Refused: the certificate is not issued by the Peppol ACCESS POINT TEST CA. Use only an OpenPeppol TEST AP certificate."
openssl verify -CAfile "$state_dir/peppol-root-test-ca.pem" -untrusted "$state_dir/ap-issuer.pem" \
  -purpose any "$state_dir/ap-certificate.pem" >/dev/null 2>&1 \
  || fail 2 "Refused: the certificate does not chain to the Peppol Root TEST CA, or it is expired or not yet valid."

subject_field() {
  openssl x509 -in "$state_dir/ap-certificate.pem" -noout -subject -nameopt multiline,utf8 \
    | sed -n "s/^ *$1 *= //p" | head -1
}
seat_id=$(subject_field commonName)
country=$(subject_field countryName)
[[ "$seat_id" =~ ^P[A-Z]{2}[0-9]{6}$ ]] || fail 2 "The certificate's common name is not a Peppol seat ID."
[[ "$country" =~ ^[A-Z]{2}$ ]] || fail 2 "The certificate has no two-letter country."
expires=$(openssl x509 -in "$state_dir/ap-certificate.pem" -noout -enddate | sed 's/^notAfter=//')
export PEPPOL_AP_KEY_ALIAS="$alias_name" PEPPOL_AP_SEAT_ID="$seat_id"
echo "Peppol TEST AP certificate accepted: seat $seat_id ($country), issuer $(subject_cn "$state_dir/ap-issuer.pem"), valid until $expires."

# Per-run secrets. The keystore password is read once into the phoss AP configuration file, which
# only the current user can read and which is deleted when the run ends.
keystore_password=""
IFS= read -r keystore_password < "$PEPPOL_AP_KEYSTORE_PASSWORD_FILE" || [[ -n "$keystore_password" ]] \
  || fail 2 "The password file is empty."
[[ "$keystore_password" != *'${'* ]] || fail 2 "Passwords that contain '\${' are not supported by the phoss AP configuration."
escape_property() { local value=${1//\\/\\\\}; printf '%s' "$value"; }
printf '%s' 'password' > "$state_dir/phoss-smp-password"
postgres_password=$(openssl rand -hex 24)
printf '%s' "$postgres_password" > "$state_dir/postgres-password"
openssl rand -hex 24 | tr -d '\n' > "$state_dir/phoss-ap-token"
{
  printf '%s\n' \
    'global.datapath=/var/phoss-ap/data/' \
    'phossap.jdbc.url=jdbc:postgresql://postgres:5432/phoss-ap' \
    'phossap.jdbc.user=peppol' \
    "phossap.jdbc.password=$postgres_password" \
    'peppol.stage=test' \
    "peppol.owner.seatid=$seat_id" \
    "peppol.owner.countrycode=$country" \
    "phase4.api.requiredtoken=$(cat "$state_dir/phoss-ap-token")" \
    'peppol.receiver-check.mode=none' \
    'mls.sending.enabled=true' \
    'mls.sending.trigger=auto' \
    'mls.sending.retry-max-duration=1m' \
    'peppol.dns.servers=10.253.53.10' \
    'smpclient.truststore.type=PKCS12' \
    'smpclient.truststore.path=/var/phoss-ap/smp-trust/lab-smp-trust.p12' \
    'smpclient.truststore.password=peppol-lab' \
    'archival.scheduler.enabled=false' \
    'org.apache.wss4j.crypto.merlin.keystore.type=pkcs12' \
    'org.apache.wss4j.crypto.merlin.keystore.file=/run/secrets/peppol_ap_keystore' \
    "org.apache.wss4j.crypto.merlin.keystore.password=$(escape_property "$keystore_password")" \
    "org.apache.wss4j.crypto.merlin.keystore.alias=$(escape_property "$alias_name")" \
    "org.apache.wss4j.crypto.merlin.keystore.private.password=$(escape_property "$keystore_password")" \
    'forwarding.mode=filesystem' \
    'forwarding.filesystem.directory=/var/phoss-ap/data/forwarded/' \
    'forwarding.filesystem.layout=flat' \
    'forwarding.filesystem.filename-pattern={sbdh-instance-id}' \
    'forwarding.mls-copy.enabled=true' \
    'forwarding.mls-copy.mode=filesystem' \
    'forwarding.mls-copy.filesystem.directory=/var/phoss-ap/data/mls-copy/' \
    'forwarding.mls-copy.filesystem.layout=flat' \
    'forwarding.mls-copy.filesystem.filename-pattern={sbdh-instance-id}'
} > "$state_dir/phoss-ap.properties"
keystore_password=""
unset postgres_password keystore_password

started=true
"${compose[@]}" -f "$compose_file" run --rm --no-deps smp-keystore-init
"${compose[@]}" -f "$compose_file" up -d --no-deps --wait --wait-timeout 180 phoss-smp postgres
if ! "${compose[@]}" -f "$compose_file" up -d --no-deps --wait --wait-timeout 300 phoss-ap; then
  "${compose[@]}" -f "$compose_file" logs --no-color phoss-ap > "$script_dir/reports/phoss-ap.log" 2>&1 || true
  fail 3 "phoss AP did not become ready. Its log is in examples/phoss-ap-route/reports/phoss-ap.log."
fi

status=0
"${compose[@]}" -f "$compose_file" run --rm --no-deps peppol-lab || status=$?
if [[ $status -ne 0 ]]; then
  # Kept for diagnosis only, in the git-ignored reports directory. It can contain identifiers.
  "${compose[@]}" -f "$compose_file" logs --no-color phoss-ap > "$script_dir/reports/phoss-ap.log" 2>&1 || true
  echo "phoss AP log saved to examples/phoss-ap-route/reports/phoss-ap.log" >&2
fi
exit "$status"
