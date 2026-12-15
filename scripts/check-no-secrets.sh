#!/usr/bin/env bash
# Fails when the repo (tracked + untracked, not ignored) contains password-like literals,
# a tracked .env, or a URI with an embedded password. Never prints the matched value.
set -euo pipefail
export MSYS_NO_PATHCONV=1
cd "$(dirname "$0")/.."

fail=0
report() { echo "FAIL: $1"; fail=1; }

if git ls-files --error-unmatch .env >/dev/null 2>&1; then
  report ".env is tracked by git"
fi

# Candidate files: tracked and untracked-but-not-ignored, minus lock files and this script.
mapfile -t files < <(git ls-files -co --exclude-standard | grep -vE '(^|/)package-lock\.json$|^scripts/check-no-secrets\.sh$|^backend/mvnw(\.cmd)?$' || true)

# key = literal value, where the value is not a ${PLACEHOLDER}, empty, or a $ reference.
literal_re='(password|passwd|pwd|secret|api[_-]?key|token)[[:space:]]*[:=][[:space:]]*["'"'"']?[A-Za-z0-9!@#%^&*_+.-]{3,}'
# scheme://user:pass@host with a non-placeholder password.
uri_re='://[^/[:space:]:@$]+:[^/[:space:]@$]+@'

for f in "${files[@]}"; do
  [ -f "$f" ] || continue
  if grep -Iqi -E "$literal_re" "$f"; then
    report "password-like literal in $f (line numbers: $(grep -Ini -E "$literal_re" "$f" | cut -d: -f1 | paste -sd, -))"
  fi
  if grep -Iq -E "$uri_re" "$f"; then
    report "URI with embedded password in $f"
  fi
done

if [ "$fail" -eq 0 ]; then
  echo "check-no-secrets: OK (${#files[@]} files scanned)"
fi
exit "$fail"
