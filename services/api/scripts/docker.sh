#!/usr/bin/env bash
# Compose reads .env itself. Never source deployment configuration as shell code.
set -euo pipefail
set +x
umask 077

die() { printf '%s\n' "$*" >&2; exit 1; }
usage() {
  cat <<'HELP'
Usage: scripts/docker.sh [--prebuilt] [--apns] [--fcm] COMMAND
  init https://sim.example.com [IMAGE]   Create .env only if absent
  up                                     Start or upgrade and wait for health
  admin                                  Initialize the first administrator
  backup [DIRECTORY]                     Save a verified online SQLite snapshot
  restore BACKUP_DIRECTORY               Restore only to an empty, inactive volume

Use COMPOSE_PROJECT_NAME to select the same project as docker compose -p.
HELP
}

api=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
files=(-f compose.yaml)
while (($#)); do
  case "$1" in
    --prebuilt) files[1]=compose.prebuilt.yaml ;;
    --apns) files+=(-f "$api/compose.apns.yaml") ;;
    --fcm) files+=(-f "$api/compose.fcm.yaml") ;;
    -h|--help) usage; exit 0 ;;
    *) break ;;
  esac
  shift
done
(($#)) || { usage >&2; exit 2; }
command=$1
shift
compose() {
  (cd "$api" && docker compose "${files[@]}" "$@")
}
database_helper() {
  cat "$api/scripts/docker-database.mjs"
}

case "$command" in
  init)
    [[ ${1:-} =~ ^https://[A-Za-z0-9.-]+(:[0-9]{1,5})?$ ]] || die "Provide an HTTPS origin without path or trailing slash."
    if [[ ${files[1]} == compose.prebuilt.yaml ]]; then
      [[ $# == 2 && $2 =~ ^[a-z0-9][A-Za-z0-9_./:@-]+$ ]] || die "Specify a prebuilt image tag or digest."
    else
      [[ $# == 1 ]] || die "Use --prebuilt to specify an image."
    fi
    [[ ! -e $api/.env && ! -L $api/.env ]] || die "Existing .env left unchanged."
    set -C
    {
      printf 'PUBLIC_ORIGIN=%s\nSIMLINK_PORT=8787\n' "$1"
      if [[ ${files[1]} == compose.prebuilt.yaml ]]; then
        printf 'SIMLINK_IMAGE=%s\nSIMLINK_PULL_POLICY=missing\n' "$2"
      fi
    } > "$api/.env"
    ;;
  up)
    (($# == 0)) || die "Unexpected arguments."
    if [[ ${files[1]} == compose.prebuilt.yaml ]]; then
      compose up -d --no-build --wait
    else
      compose up -d --build --wait
    fi
    ;;
  admin)
    (($# == 0)) || die "Unexpected arguments."
    if [[ -t 0 ]]; then
      read -r -s -p '管理员密码（至少 12 个字符） ' password
      printf '\n'
      read -r -s -p '再次输入密码 ' confirmation
      printf '\n'
      [[ $password == "$confirmation" ]] || die "Passwords do not match."
      printf '%s' "$password" | compose exec -T api node src/admin.mjs
    else
      compose exec -T api node src/admin.mjs
    fi
    ;;
  backup)
    (($# <= 1)) || die "Specify at most one backup directory."
    if command -v sha256sum >/dev/null; then
      checksum=(sha256sum)
    elif command -v shasum >/dev/null; then
      checksum=(shasum -a 256)
    else
      die "Install sha256sum or shasum."
    fi
    dest=${1:-"$api/backups"}
    mkdir -p -- "$dest"
    snapshot=$(mktemp -d "$dest/simlink-$(date -u +%Y%m%dT%H%M%SZ)-XXXXXXXX")
    trap 'rm -f -- "$snapshot/simlink.sqlite.partial"' EXIT
    compose exec -T api node --input-type=module -e "$(database_helper)" backup > "$snapshot/simlink.sqlite.partial"
    [[ -s $snapshot/simlink.sqlite.partial ]] || die "Empty backup."
    mv -- "$snapshot/simlink.sqlite.partial" "$snapshot/simlink.sqlite"
    (cd "$snapshot" && "${checksum[@]}" simlink.sqlite > SHA256SUMS)
    printf '%s\n' "$snapshot"
    ;;
  restore)
    (($# == 1)) || die "Specify the directory printed by backup."
    snapshot=$1
    [[ -f $snapshot/simlink.sqlite && -f $snapshot/SHA256SUMS ]] || die "Missing database or checksum."
    read -r digest name < "$snapshot/SHA256SUMS"
    [[ $digest =~ ^[a-f0-9]{64}$ && $name == simlink.sqlite ]] || die "Invalid checksum file."
    running=$(compose ps -q api)
    [[ -z $running ]] || die "API is running. Select a new, empty Compose project."
    # Never start the HTTP server or its delivery jobs as part of a restore.
    compose run --rm --no-deps -T --pull never --entrypoint node api \
      --input-type=module -e "$(database_helper)" restore "$digest" < "$snapshot/simlink.sqlite"
    ;;
  *) usage >&2; exit 2 ;;
esac
