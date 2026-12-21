#!/bin/bash
set -euo pipefail
KEYSTORE="$1"
PASSWORD="$2"
BUILD="$3"
WATCH_CODE=$( (git rev-parse HEAD:app-wearos HEAD:net/sync/wear-interface; \
    grep -E 'name="(plus_wear|wearos)_' ui/i18n/src/main/res/values/strings.xml) | sha256sum | cut -c1-16)
SIGNING=(-PreleaseStoreFile="$KEYSTORE" -PreleaseStorePassword="$PASSWORD" \
    -PreleaseKeyAlias=antennapodplus -PreleaseKeyPassword="$PASSWORD" -PplusBuildNumber="$BUILD")

./gradlew :app-wearos:assemblePlayRelease "${SIGNING[@]}" -PplusWatchCode="$WATCH_CODE"

ASSETS=app/src/play/assets
mkdir -p "$ASSETS"
cp "$(ls app-wearos/build/outputs/apk/play/release/*.apk | head -n 1)" "$ASSETS/plus-watch.apk"
printf '{"build": %s, "code": "%s", "size": %s, "sha256": "%s"}\n' "$BUILD" "$WATCH_CODE" \
    "$(stat -c %s "$ASSETS/plus-watch.apk")" "$(sha256sum "$ASSETS/plus-watch.apk" | cut -d' ' -f1)" \
    > "$ASSETS/plus-watch.json"

./gradlew :app:assemblePlayRelease "${SIGNING[@]}"
