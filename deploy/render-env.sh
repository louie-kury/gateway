#!/usr/bin/env bash
# 업로드한 env 파일, GitHub Actions 변수, 비밀 파일을 합쳐 런타임 파일을 만든다.
# 값은 출력하지 않는다.
set -euo pipefail

base_file=
output=
keys_file=
optional_file=
alias_file=
variable_keys_file=
secrets_file=
secrets_dir=
allow_unresolved=0

while [[ $# -gt 0 ]]; do
  case "$1" in
    --base) base_file=$2; shift 2 ;;
    --output) output=$2; shift 2 ;;
    --keys) keys_file=$2; shift 2 ;;
    --optional) optional_file=$2; shift 2 ;;
    --aliases) alias_file=$2; shift 2 ;;
    --variables) variable_keys_file=$2; shift 2 ;;
    --secrets-file) secrets_file=$2; shift 2 ;;
    --secrets-dir) secrets_dir=$2; shift 2 ;;
    --allow-unresolved) allow_unresolved=1; shift ;;
    *) echo "알 수 없는 인자: $1" >&2; exit 1 ;;
  esac
done

[[ -n "$base_file" && -n "$output" && -f "$base_file" ]] || { echo "환경 파일이 없습니다." >&2; exit 1; }

python3 - "$base_file" "$output" "$keys_file" "$optional_file" "$alias_file" "$variable_keys_file" "$secrets_file" "$secrets_dir" "$allow_unresolved" <<'PY'
import os, re, sys

base, output, keys_file, optional_file, alias_file, variable_file, secrets_file, secrets_dir, allow = sys.argv[1:]
allow = allow == "1"
token = re.compile(r"\$\{([A-Za-z_][A-Za-z0-9_]*)\}")

def parse(text):
    result = {}
    order = []
    for raw in text.splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        if "=" not in raw:
            raise SystemExit("환경 파일에 이름 없는 줄이 있습니다.")
        name, value = raw.split("=", 1)
        name = name.strip()
        if len(value) >= 2 and value[0] == value[-1] and value[0] in {'"', "'"}:
            value = value[1:-1]
        if name not in result:
            order.append(name)
        result[name] = value
    return result, order

def names(path):
    if not path or not os.path.isfile(path):
        return []
    found = []
    with open(path, encoding="utf-8") as handle:
        for raw in handle:
            line = raw.strip()
            if line and not line.startswith("#"):
                found.append(line.split()[0])
    return found

def read_file(path):
    with open(path, encoding="utf-8") as handle:
        return handle.read()

values, order = parse(read_file(base))
secret_path = secrets_file
if not secret_path and secrets_dir:
    secret_path = os.path.join(secrets_dir, ".env")
secrets = {}
if secret_path and os.path.isfile(secret_path):
    secrets, _ = parse(read_file(secret_path))

def put(name, value):
    if name not in values:
        order.append(name)
    values[name] = value

for name in names(keys_file):
    from_env = os.environ.get(name, "")
    if from_env:
        put(name, from_env)
    elif secrets.get(name, ""):
        put(name, secrets[name])

override = os.environ.get("SERVICE_ENV_OVERRIDE", "")
if override.strip():
    parsed, parsed_order = parse(override)
    for name in parsed_order:
        put(name, parsed[name])

for name in names(variable_file):
    from_var = os.environ.get(f"GH_VAR_{name}", "")
    if from_var:
        put(name, from_var)

if alias_file and os.path.isfile(alias_file):
    with open(alias_file, encoding="utf-8") as handle:
        for raw in handle:
            line = raw.strip()
            if not line or line.startswith("#"):
                continue
            parts = line.split()
            if len(parts) != 2:
                raise SystemExit("별칭 파일은 대상 키와 원본 키만 적습니다.")
            current = values.get(parts[0], "")
            if current in ("", f"${{{parts[0]}}}"):
                source = os.environ.get(parts[1], "") or secrets.get(parts[1], "")
                if source:
                    put(parts[0], source)

for _ in range(8):
    changed = False
    for name in list(order):
        def replace(match, name=name):
            key = match.group(1)
            if key in values and "${" not in values[key]:
                return values[key]
            return match.group(0)
        updated = token.sub(replace, values[name])
        if updated != values[name]:
            values[name] = updated
            changed = True
    if not changed:
        break

optional = set(names(optional_file))
missing = []
for name in order:
    found = token.findall(values[name])
    if not found:
        continue
    if name in optional or all(item in optional for item in found):
        values[name] = token.sub("", values[name])
    elif not allow:
        missing.extend(found)
if missing:
    unique = []
    for item in missing:
        if item not in unique:
            unique.append(item)
    raise SystemExit("환경 값이 비어 있습니다: " + ", ".join(unique))

parent = os.path.dirname(output)
if parent:
    os.makedirs(parent, exist_ok=True)
with open(output, "w", encoding="utf-8", newline="\n") as handle:
    for name in order:
        handle.write(f"{name}={values[name]}\n")
os.chmod(output, 0o600)
PY
