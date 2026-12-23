#!/usr/bin/env bash
# One disposable Linux CI runner only. No application secrets, external DB or published image.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_ENVIRONMENT:-}" == github-hosted ]]
umask 077
d=$(mktemp -d)
tag="jg-check-$(openssl rand -hex 6)"
cleanup() {
  docker rm -fv "$tag-api" "$tag-db" "$tag-s3" >/dev/null 2>&1 || true
  docker network rm "$tag" >/dev/null 2>&1 || true
  docker image rm "$tag" >/dev/null 2>&1 || true
  rm -rf -- "$d"
}
trap cleanup EXIT
trap 'echo "Rehearsal failed on line $LINENO"' ERR
docker build -f deploy/Dockerfile -t "$tag" . || docker build -f deploy/Dockerfile -t "$tag" .
docker network create --internal "$tag" >/dev/null
mkdir "$d"/{tls,db,secrets}
openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj /CN=RehearsalCA -keyout "$d/ca.key" -out "$d/ca.crt" 2>/dev/null
for pair in tls:app.example.invalid db:db.example.invalid; do
  dir="$d/${pair%:*}"
  host="${pair#*:}"
  openssl req -new -newkey rsa:2048 -nodes -subj "/CN=$host" -keyout "$dir/privkey.pem" -out "$d/request" 2>/dev/null
  echo "subjectAltName=DNS:$host" > "$d/san"
  openssl x509 -req -days 1 -in "$d/request" -CA "$d/ca.crt" -CAkey "$d/ca.key" -CAcreateserial \
    -extfile "$d/san" -out "$dir/fullchain.pem"
done
cp "$d/ca.crt" "$d/db/"
keytool -importcert -noprompt -alias local -file "$d/ca.crt" -keystore "$d/trust.p12" -storepass changeit
pass=$(openssl rand -hex 20)
printf %s "$pass" > "$d/secrets/db-password"
for k in stt-key analysis-key;do printf synthetic > "$d/secrets/$k";done
# Only ephemeral certificates and synthetic credentials inside a fresh runner.
chmod 755 "$d"/{tls,db,secrets}
chmod 644 "$d"/{tls,db,secrets}/* "$d/trust.p12" "$d/ca.crt"
docker run -d --name "$tag-db" --network "$tag" --network-alias db.example.invalid \
  -e MYSQL_DATABASE=jinsang_prod -e MYSQL_USER=jinsang_service -e MYSQL_PASSWORD="$pass" \
  -e MYSQL_ROOT_PASSWORD="$pass" -v "$d/db:/cert:ro" mysql:8.4.13 \
  --ssl-ca=/cert/ca.crt --ssl-cert=/cert/fullchain.pem --ssl-key=/cert/privkey.pem --require-secure-transport=ON
docker run -d --name "$tag-s3" --network "$tag" motoserver/moto:5.1.12
ip() { docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' "$1"; }
store="http://$(ip "$tag-s3"):5000/rehearsal-private"
curl --retry 12 --retry-all-errors --retry-delay 2 -fsS -X PUT "$store" >/dev/null
sql() { docker exec -i -e MYSQL_PWD="$pass" "$tag-db" mysql -uroot -N -B "$@"; }
for i in {1..60};do
  if docker exec -e MYSQL_PWD="$pass" "$tag-db" mysql -h127.0.0.1 -ujinsang_service jinsang_prod -e 'SELECT 1' 2>/dev/null;then break;fi
  sleep 2
done
docker run -d --name "$tag-api" --network "$tag" --read-only --tmpfs /tmp:size=512m,mode=1777,nosuid,nodev,noexec \
  --cap-drop ALL --security-opt no-new-privileges:true --memory=2g --pids-limit 256 \
  -e JG_DOMAIN=app.example.invalid -e JG_DB_HOST=db.example.invalid -e JG_ANALYSIS_MODEL=synthetic \
  -e JG_ANALYSIS_ENDPOINT=https://model.example.invalid -e JG_AUDIO_BUCKET=rehearsal-private -e JG_AUDIO_REGION=us-east-1 \
  -e AWS_ACCESS_KEY_ID=synthetic -e AWS_SECRET_ACCESS_KEY=synthetic -e AWS_ENDPOINT_URL_S3="${store%/*}" \
  -e JAVA_TOOL_OPTIONS='-Djavax.net.ssl.trustStore=/trust.p12 -Djavax.net.ssl.trustStorePassword=changeit' \
  -e CURL_CA_BUNDLE=/ca.crt -v "$d/trust.p12:/trust.p12:ro" -v "$d/ca.crt:/ca.crt:ro" \
  -v "$d/tls:/run/tls:ro" -v "$d/secrets:/run/secrets:ro" "$tag"
base=https://app.example.invalid:8443
addr=$(ip "$tag-api")
web() { curl --noproxy '*' --max-time 20 -fsS --cacert "$d/ca.crt" --resolve "app.example.invalid:8443:$addr" "$@"; }
for i in {1..60};do
  if web "$base/api/v1/health" 2>/dev/null | jq -e '.database=="UP"' >/dev/null; then break; fi
  [[ $(docker inspect -f '{{.State.Running}}' "$tag-api") == true ]] || break
  sleep 2
done
web -D "$d/headers" "$base/" >"$d/page" || { docker logs "$tag-api" 2>&1 | tail -80; exit 1; }
grep -q 'id="app"' "$d/page"
grep -qi '^strict-transport-security: max-age=' "$d/headers"
grep -qi "^content-security-policy: .*frame-ancestors 'none'" "$d/headers"
grep -qi '^permissions-policy: microphone=(self)' "$d/headers"
[[ $(sql jinsang_prod -e 'SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1') -ge 15 ]]
echo 'PASS HTTPS, response headers, Vue and Flyway'
api() { web -b "$d/session" -c "$d/session" -H 'X-Jinsang-Request: 1' -H "Origin: $base" "$@"; }
for endpoint in members sessions; do
  api -H 'Content-Type: application/json' --data '{"email":"rehearsal@example.invalid","password":"Synthetic-Example-9183!"}' \
    "$base/api/v1/$endpoint" >/dev/null
done
docker exec "$tag-api" ffmpeg -loglevel error -f lavfi -i sine=r=8000:d=2 /tmp/tone.wav
docker exec "$tag-api" cat /tmp/tone.wav > "$d/tone.wav"
id=$(api -F "audio=@$d/tone.wav;type=audio/wav" -F 'sttConsent=true' -F 'recordedAt=2026-01-01T00:00:00.000Z' \
  -H "Idempotency-Key: $(cat /proc/sys/kernel/random/uuid)" "$base/api/v1/records" | jq -er .recordId)
[[ "$id" =~ ^[1-9][0-9]*$ ]]
rec="$base/api/v1/records/$id"
api "$rec/audio?download=true" > "$d/out"
cmp "$d/tone.wav" "$d/out"
api -H 'Range: bytes=40-79' "$rec/audio" > "$d/part"
cmp "$d/part" <(dd if="$d/out" bs=1 skip=40 count=40 status=none)
key=$(sql jinsang_prod -e 'SELECT object_key FROM private_audio_object WHERE asset_id IS NOT NULL')
[[ -n "$key" ]]
echo 'PASS authenticated audio upload, download and range'
signed() {
  curl --noproxy '*' --max-time 20 --aws-sigv4 'aws:amz:us-east-1:s3' --user synthetic:synthetic \
    -H 'x-amz-content-sha256: e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855' "$@"
}
anon_status=$(curl --noproxy '*' --max-time 20 -sS -o /dev/null -w '%{http_code}' "$store/audio/$key")
if [[ "$anon_status" != 403 ]]; then
  echo "Unexpected anonymous S3 status: $anon_status" >&2
  exit 1
fi
signed_status=$(signed -sS -o "$d/remote" -w '%{http_code}' "$store/audio/$key")
if [[ "$signed_status" != 200 ]]; then
  echo "Unexpected signed S3 status: $signed_status" >&2
  exit 1
fi
cmp "$d/remote" "$d/out"
api -X DELETE "$rec" >/dev/null
[[ $(api -o /dev/null -w '%{http_code}' "$rec/audio" 2>/dev/null || true) == 404 ]]
for i in {1..45}; do
  [[ $(sql jinsang_prod -e 'SELECT COUNT(*) FROM private_audio_object') == 0 ]] && break
  sleep 2
done
[[ $(sql jinsang_prod -e 'SELECT COUNT(*) FROM private_audio_object') == 0 ]]
deleted_status=$(signed -sS -o /dev/null -w '%{http_code}' "$store/audio/$key")
if [[ "$deleted_status" != 404 ]]; then
  echo "Unexpected post-delete S3 status: $deleted_status" >&2
  exit 1
fi
echo 'PASS login, FFmpeg, emulated S3, Range, download and deferred deletion'
restore_start=$(date +%s%3N)
docker exec -e MYSQL_PWD="$pass" "$tag-db" mysqldump -uroot --single-transaction --no-tablespaces jinsang_prod > "$d/backup.sql"
sql -e 'CREATE DATABASE rehearsal_restore'
sql rehearsal_restore < "$d/backup.sql"
restore_ms=$(( $(date +%s%3N) - restore_start ))
audit_out=$(sql rehearsal_restore < deploy/audit.sql)
printf '%s\n' "$audit_out"
# Every alert and post-deletion count in audit.sql must be zero.
while IFS= read -r line; do
  for cell in $line; do
    [[ "$cell" == 0 ]] || { echo "Non-zero audit metric: $line" >&2; exit 1; }
  done
done <<< "$audit_out"
for table in analysis_session audio_asset recorded_audio_blob private_audio_object; do
  [[ $(sql rehearsal_restore -e "SELECT COUNT(*) FROM $table") == 0 ]]
done
[[ $(sql rehearsal_restore -e 'SELECT COUNT(*) FROM app_user') == 1 ]]
echo "PASS restore to separate schema from post-deletion backup (restoreMs=$restore_ms)"
