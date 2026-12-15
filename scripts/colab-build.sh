#!/usr/bin/env bash
# Builds the debug APK of the current working tree (uncommitted changes included)
# on a Google Colab VM and downloads it to build/colab/app-debug.apk.
#
# Usage: bash scripts/colab-build.sh [gradle task...]   # default: assembleDebug
#        IME_FETCH=<repo-relative-path> bash scripts/colab-build.sh [gradle task...]
#
# When IME_FETCH is set, the target path on Colab is archived and extracted to
# build/colab/fetch/<path>/. When Gradle fails, app/build/reports/tests is also
# fetched to build/colab/fetch/app/build/reports/tests/ if present.
#
# Shares the silan-pool-1..3 sessions and their flocks with silan-hq/04-ops/colab-check.sh,
# so it waits when every slot is busy. The Android SDK, Gradle cache and fetched deps are
# cached per VM under /content/ime-*; a cold VM spends ~5 minutes installing them.
set -euo pipefail

COLAB=${COLAB:-/home/ubuntu/.local/share/colab-cli-venv/bin/colab}
POOL=3
LOCKDIR=/tmp/silan-colab-locks
TASKS=${*:-assembleDebug}
FETCH_REL=${IME_FETCH:-}
FETCH_REL=${FETCH_REL#./}
FETCH_REL=${FETCH_REL%/}
if [ -n "$FETCH_REL" ]; then
  if [[ "$FETCH_REL" == /* || "$FETCH_REL" == ".." || "$FETCH_REL" == ../* || "$FETCH_REL" == */../* || "$FETCH_REL" == */.. || ! "$FETCH_REL" =~ ^[A-Za-z0-9._/-]+$ ]]; then
    echo "[ime-colab] invalid IME_FETCH path: $IME_FETCH" >&2
    exit 2
  fi
fi
ROOT=$(git -C "$(dirname "$0")" rev-parse --show-toplevel)
cd "$ROOT"
RUN=$(date +%s)-$$
WORK=$(mktemp -d "${TMPDIR:-/tmp}/ime-colab.XXXXXX")
trap 'rm -rf "$WORK"' EXIT

ct() { local s=$1; shift; timeout -k 30 "$s" "$COLAB" "$@" 2> >(grep -v -i -e keyring -e 'new version' -e 'colab update' -e enable_update_check >&2); }

mkdir -p "$LOCKDIR"
SLOT=""; waited=0
while [ -z "$SLOT" ]; do
  live=$(ct 120 sessions </dev/null 2>/dev/null | grep -oE '^\[silan-pool-[0-9]+\]' | tr -dc '0-9\n' || true)
  order=$( (printf '%s\n' $live; seq 1 $POOL) | awk 'NF && !seen[$0]++' )
  for i in $order; do
    exec {LFD}>"$LOCKDIR/pool$i.lock"
    if flock -n "$LFD"; then SLOT=$i; break; fi
    exec {LFD}>&-
  done
  if [ -z "$SLOT" ]; then
    [ $waited = 0 ] && echo "[ime-colab] all $POOL Colab slots busy, waiting..." >&2
    waited=1; sleep 10
  fi
done
NAME="silan-pool-$SLOT"
rexec() { ct $(( $1 + 180 )) exec -s "$NAME" --timeout "$1" -f "$2"; }

if ! ct 120 sessions </dev/null 2>/dev/null | grep -q "^\[$NAME\]"; then
  for attempt in $(seq 1 30); do
    ct 600 new -s "$NAME" --high-mem </dev/null >"$WORK/new.log" 2>&1 && break
    [ "$attempt" = 30 ] && { cat "$WORK/new.log" >&2; echo "IME_RC=99 (no session)"; exit 99; }
    sleep 20
  done
fi

# Tracked + untracked-but-not-ignored files, so local edits build without a commit.
git ls-files -z --cached --others --exclude-standard | tar --null -T - -czf "$WORK/src.tgz"
printf '%%%%bash\nmkdir -p /content/ime-up && rm -f /content/ime-up/src-*.tgz\necho READY\n' >"$WORK/prep.sh"
# `colab exec` sometimes drops its connection ("Connection was lost"); every step is safe to repeat.
retry() { local n; for n in 1 2 3; do "$@" && return 0; echo "[ime-colab] retrying after a dropped Colab call" >&2; sleep 10; done; return 1; }
answers() { grep -q "$1" <<< "$(rexec 120 "$2" || true)"; }
retry answers READY "$WORK/prep.sh" || { echo "IME_RC=99 ($NAME did not answer)"; exit 99; }
retry ct 900 upload -s "$NAME" "$WORK/src.tgz" "/content/ime-up/src-$RUN.tgz" </dev/null >/dev/null

cat >"$WORK/job.sh" <<EOF
trap 'touch /content/ime-$RUN.done' EXIT
trap 'echo "failed at line \$LINENO: \$BASH_COMMAND"; echo IME_RC=96' ERR
set -eo pipefail
export ANDROID_HOME=/content/ime-sdk ANDROID_SDK_ROOT=/content/ime-sdk GRADLE_USER_HOME=/content/ime-gradle
if [ ! -d /usr/lib/jvm/java-17-openjdk-amd64 ]; then
  apt-get -qq update >/dev/null && apt-get -qq install -y openjdk-17-jdk-headless >/dev/null
fi
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 PATH=/usr/lib/jvm/java-17-openjdk-amd64/bin:\$PATH
if [ ! -f \$ANDROID_HOME/.ok ]; then
  mkdir -p \$ANDROID_HOME/cmdline-tools && cd /tmp
  curl -fsSL -o clt.zip https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
  rm -rf cmdline-tools && unzip -q clt.zip && rm -rf \$ANDROID_HOME/cmdline-tools/latest && mv cmdline-tools \$ANDROID_HOME/cmdline-tools/latest
  (yes || true) | \$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager --licenses >/dev/null || true
  \$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager "platforms;android-35" "build-tools;35.0.0" "ndk;28.0.13004108" "cmake;3.31.6" "platform-tools" >/tmp/sdk.log || { tail -20 /tmp/sdk.log; false; }
  touch \$ANDROID_HOME/.ok
fi
D=/content/ime-run/$RUN
rm -rf /content/ime-run && mkdir -p \$D && tar -xzf /content/ime-up/src-$RUN.tgz -C \$D && cd \$D
# fetch-deps caches by pinned revision; keep its outputs on the VM between runs.
mkdir -p /content/ime-cache/third_party /content/ime-cache/rime-assets
ln -sfn /content/ime-cache/third_party third_party
mkdir -p app/src/main/assets && ln -sfn /content/ime-cache/rime-assets app/src/main/assets/rime
bash scripts/fetch-deps.sh
echo "sdk.dir=\$ANDROID_HOME" > local.properties
rc=0; ./gradlew --no-daemon -q $TASKS >/tmp/ime-gradle.log 2>&1 || rc=\$?
tail -60 /tmp/ime-gradle.log
mkdir -p /content/ime-out && rm -f /content/ime-out/*.apk /content/ime-out/fetch.tgz /content/ime-out/test-reports.tgz
cp app/build/outputs/apk/debug/app-debug.apk /content/ime-out/app-debug.apk 2>/dev/null || true
if [ -n "$FETCH_REL" ]; then
  if [ -d "$FETCH_REL" ]; then
    tar -C "$FETCH_REL" -czf /content/ime-out/fetch.tgz .
    echo "IME_FETCH_OK=dir"
  elif [ -f "$FETCH_REL" ]; then
    tar -C "\$(dirname "$FETCH_REL")" -czf /content/ime-out/fetch.tgz "\$(basename "$FETCH_REL")"
    echo "IME_FETCH_OK=file"
  else
    echo "IME_FETCH_MISSING=$FETCH_REL"
  fi
fi
if [ "\$rc" != 0 ] && [ -d app/build/reports/tests ]; then
  tar -C app/build/reports/tests -czf /content/ime-out/test-reports.tgz .
  echo "IME_REPORTS_OK=1"
fi
echo "IME_RC=\$rc"
EOF
retry ct 900 upload -s "$NAME" "$WORK/job.sh" "/content/ime-up/job-$RUN.sh" </dev/null >/dev/null
printf '%%%%bash\nif [ ! -f /content/ime-%s.started ]; then touch /content/ime-%s.started; setsid nohup bash /content/ime-up/job-%s.sh >/content/ime-%s.out 2>&1 </dev/null & fi\necho JOB_STARTED\n' "$RUN" "$RUN" "$RUN" "$RUN" >"$WORK/start.sh"
printf '%%%%bash\nif [ -f /content/ime-%s.done ]; then cat /content/ime-%s.out; echo __JOB_DONE__; else echo __JOB_RUNNING__; fi\n' "$RUN" "$RUN" >"$WORK/poll.sh"
retry answers JOB_STARTED "$WORK/start.sh" || { echo "IME_RC=99 (job did not start)"; exit 99; }
echo "[ime-colab] building '$TASKS' on $NAME (run $RUN)" >&2

OUT=""; deadline=$(( $(date +%s) + 2400 ))
while [ "$(date +%s)" -lt "$deadline" ]; do
  sleep 20
  P=$(rexec 90 "$WORK/poll.sh" 2>/dev/null || true)
  if grep -q __JOB_DONE__ <<< "$P"; then OUT=$(grep -v __JOB_DONE__ <<< "$P" || true); break; fi
done
printf '%s\n' "$OUT" >&2
[ -n "$OUT" ] || { echo "IME_RC=99 (build did not finish in time)"; exit 99; }
RC=$(printf '%s\n' "$OUT" | grep -oE 'IME_RC=[0-9]+' | tail -1 | cut -d= -f2)
if [ "${RC:-99}" = 0 ] && [[ " $TASKS " == *assembleDebug* ]]; then
  mkdir -p build/colab
  retry ct 900 download -s "$NAME" /content/ime-out/app-debug.apk build/colab/app-debug.apk </dev/null >/dev/null
  echo "[ime-colab] APK: $ROOT/build/colab/app-debug.apk ($(du -h build/colab/app-debug.apk | cut -f1))" >&2
fi
if [ -n "$FETCH_REL" ]; then
  if grep -q '^IME_FETCH_OK=dir$' <<< "$OUT"; then
    FETCH_DEST="build/colab/fetch/$FETCH_REL"
    rm -rf "$FETCH_DEST" && mkdir -p "$FETCH_DEST"
    retry ct 900 download -s "$NAME" /content/ime-out/fetch.tgz "$WORK/fetch.tgz" </dev/null >/dev/null
    tar -xzf "$WORK/fetch.tgz" -C "$FETCH_DEST"
    echo "[ime-colab] fetched: $ROOT/$FETCH_DEST ($(du -sh "$FETCH_DEST" | cut -f1))" >&2
  elif grep -q '^IME_FETCH_OK=file$' <<< "$OUT"; then
    FETCH_DEST="build/colab/fetch/$FETCH_REL"
    rm -rf "$FETCH_DEST" && mkdir -p "$(dirname "$FETCH_DEST")"
    retry ct 900 download -s "$NAME" /content/ime-out/fetch.tgz "$WORK/fetch.tgz" </dev/null >/dev/null
    tar -xzf "$WORK/fetch.tgz" -C "$(dirname "$FETCH_DEST")"
    echo "[ime-colab] fetched: $ROOT/$FETCH_DEST ($(du -sh "$FETCH_DEST" | cut -f1))" >&2
  elif grep -q '^IME_FETCH_MISSING=' <<< "$OUT"; then
    echo "[ime-colab] fetch path not found on Colab: $FETCH_REL" >&2
  fi
fi
if [ "${RC:-99}" != 0 ] && [ "$FETCH_REL" != "app/build/reports/tests" ] && grep -q '^IME_REPORTS_OK=1$' <<< "$OUT"; then
  REPORT_DEST="build/colab/fetch/app/build/reports/tests"
  rm -rf "$REPORT_DEST" && mkdir -p "$REPORT_DEST"
  if retry ct 900 download -s "$NAME" /content/ime-out/test-reports.tgz "$WORK/test-reports.tgz" </dev/null >/dev/null; then
    tar -xzf "$WORK/test-reports.tgz" -C "$REPORT_DEST"
    echo "[ime-colab] test reports: $ROOT/$REPORT_DEST" >&2
  fi
fi
exit "${RC:-99}"
