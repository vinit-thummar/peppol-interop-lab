#!/usr/bin/env bash
# Packages the agent skill in skill/peppol-interop-lab as a zip with SKILL.md at its root.
#
#   scripts/package-skill.sh 0.2.0            # from the release tag v0.2.0 (for publishing)
#   scripts/package-skill.sh --dry-run 0.2.0  # from the working tree, for local testing only
#
# The skill pins one released CLI version. Bundled scenarios and the JSON Schema are taken from the
# same tag, so they always match the JAR the skill tells the agent to download. Nothing is uploaded.
set -euo pipefail

repo=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
dry_run=false
if [[ "${1:-}" == "--dry-run" ]]; then
  dry_run=true
  shift
fi
version=${1:-}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.-]+)?$ ]] \
  || { echo "Usage: $0 [--dry-run] <released version, e.g. 0.2.0>" >&2; exit 2; }
tag="v$version"

for tool in zip git; do
  command -v "$tool" >/dev/null 2>&1 || { echo "$tool is required" >&2; exit 3; }
done

if [[ $dry_run == false ]]; then
  git -C "$repo" rev-parse -q --verify "refs/tags/$tag" >/dev/null \
    || { echo "Tag $tag does not exist. Release it first (docs/releasing.md), or use --dry-run." >&2; exit 2; }
fi

out_dir="$repo/target/skill"
stage="$out_dir/peppol-interop-lab"
suffix=$([[ $dry_run == true ]] && echo "-dry-run" || echo "")
zip_file="$out_dir/peppol-interop-lab-skill-$version$suffix.zip"
rm -rf "$stage" "$zip_file"
mkdir -p "$stage/scenarios" "$stage/references" "$stage/templates"

# Release content: from the tag, or from the working tree for a dry run.
copy_release_file() {
  local source=$1 destination=$2
  if [[ $dry_run == true ]]; then
    cp "$repo/$source" "$destination"
  else
    git -C "$repo" show "$tag:$source" > "$destination"
  fi
}
scenario_dir=peppol-lab-cli/src/main/resources/scenarios/v0.1
if [[ $dry_run == true ]]; then
  scenarios=$(cd "$repo/$scenario_dir" && ls -1 ./*.yaml | sed 's#^\./##')
else
  scenarios=$(git -C "$repo" ls-tree --name-only "$tag" "$scenario_dir/" | sed "s#^$scenario_dir/##" | grep '\.yaml$')
fi
for scenario in $scenarios; do
  copy_release_file "$scenario_dir/$scenario" "$stage/scenarios/$scenario"
done
copy_release_file peppol-lab-cli/src/main/resources/schema/scenario-v1alpha1.schema.json \
  "$stage/references/scenario-v1alpha1.schema.json"
copy_release_file LICENSE "$stage/LICENSE"
copy_release_file NOTICE "$stage/NOTICE"

# Skill content: always from the working tree, with the version filled in.
sed "s/{{LAB_VERSION}}/$version/g" "$repo/skill/peppol-interop-lab/SKILL.md" > "$stage/SKILL.md"
cp "$repo"/skill/peppol-interop-lab/references/*.md "$stage/references/"
cp "$repo"/skill/peppol-interop-lab/templates/* "$stage/templates/"

# Checks before zipping.
fail() { echo "Package check failed: $*" >&2; exit 1; }
head -1 "$stage/SKILL.md" | grep -qx -- '---' || fail "SKILL.md must start with YAML frontmatter"
frontmatter=$(awk 'NR == 1 { next } /^---$/ { exit } { print }' "$stage/SKILL.md")
grep -q '^name: [a-z0-9-]\+$' <<< "$frontmatter" || fail "frontmatter needs a lower-case name"
grep -q '^description:' <<< "$frontmatter" || fail "frontmatter needs a description"
! grep -rq '{{' "$stage" || fail "an unrendered {{placeholder}} remains"
if find "$stage" -type f \( -iname '*.p12' -o -iname '*.pfx' -o -iname '*.jks' -o -iname '*.key' \
    -o -iname '*.jar' -o -iname '*.password' -o -name '.env' \) | grep -q .; then
  fail "keystores, keys, passwords, or binaries must not be packaged"
fi
! grep -rlE 'BEGIN ([A-Z]+ )?PRIVATE KEY' "$stage" >/dev/null || fail "a private key was found"
[[ $(grep -c '' <<< "$scenarios") -ge 1 ]] || fail "no scenarios were copied"

# Deterministic zip: fixed timestamps, sorted entries, no extra attributes, SKILL.md at the root.
find "$stage" -exec touch -h -t 202601010000 {} +
(cd "$stage" && find . -type f | sed 's#^\./##' | LC_ALL=C sort | zip -X -q "$zip_file" -@)
size=$(wc -c < "$zip_file" | tr -d ' ')
(( size < 50 * 1024 * 1024 )) || fail "the zip is larger than 50 MB"

echo "Created $zip_file ($size bytes, $(grep -c '' <<< "$scenarios") scenarios)"
if command -v shasum >/dev/null 2>&1; then shasum -a 256 "$zip_file"; else sha256sum "$zip_file"; fi
[[ $dry_run == false ]] || echo "Dry run: built from the working tree. Do not publish this zip."
