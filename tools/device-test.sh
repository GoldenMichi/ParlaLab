#!/bin/bash
# Instala la app en el Android conectado, ejecuta DeviceTest y guarda registro y capturas en device-test/
set -u
mkdir -p device-test
./gradlew :app:installDebug :app:installDebugAndroidTest || exit 1
adb install -r nuevas/ia-antigua.apk || exit 1
# AnkiDroid tiene que abrirse una vez para crear su colección
if adb install -r ankidroid.apk; then
    adb shell appops set com.ichi2.anki MANAGE_EXTERNAL_STORAGE allow
    adb shell monkey -p com.ichi2.anki -c android.intent.category.LAUNCHER 1 > /dev/null
    sleep 12
    for i in 1 2 3; do
        adb shell uiautomator dump /sdcard/ui.xml > /dev/null
        adb shell cat /sdcard/ui.xml | grep -oE 'text="[^"]+"[^>]*bounds="[^"]+"' | sed -E 's/" .*bounds=/" /' | head -20 | sed "s/^/ANKI $i /"
        at=$(adb shell cat /sdcard/ui.xml | grep -oiE 'text="(Get started|Continue|OK|Grant|Allow)"[^>]*bounds="[^"]+"' | head -1 | grep -oE '[0-9]+' | tail -4 | tr '\n' ' ')
        [ -n "$at" ] && set -- $at && adb shell input tap $((($1 + $3) / 2)) $((($2 + $4) / 2))
        sleep 5
    done
    adb shell input keyevent HOME
fi
# Los avisos de otras apps del emulador taparían las capturas
adb shell settings put global hide_error_dialogs 1
adb logcat -G 16M
adb logcat -c
runner=com.parlalab.app.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w -e notClass com.parlalab.app.AiSwitchTest $runner | tee device-test/resultado.txt
# La completa nueva se instala junto a la ligera antigua. En un proceso nuevo, para tener memoria libre
adb install -r nuevas/ia-completa-debug.apk
echo "IA instaladas:"; adb shell pm list packages com.parlalab.ia
adb shell am instrument -w -e class com.parlalab.app.AiSwitchTest#switchesBetweenBoth $runner | tee -a device-test/resultado.txt
# Y las dos nuevas entre sí
adb uninstall com.parlalab.ia
adb install -r nuevas/ia-ligera-debug.apk
echo "IA instaladas:"; adb shell pm list packages com.parlalab.ia
adb shell am instrument -w -e class com.parlalab.app.AiSwitchTest#newOnesLiveTogether $runner | tee -a device-test/resultado.txt
# La app tal como la abre el usuario
adb shell am start -W -n com.parlalab.app/.MainActivity
sleep 6
adb exec-out screencap -p > device-test/app.png
echo "PROCESO $(adb shell pidof com.parlalab.app)"
echo "CAPTURA app.png $(base64 -w0 device-test/app.png)"
adb logcat -d > device-test/logcat.txt
adb pull /sdcard/Android/data/com.parlalab.app/files/shots device-test/ || true
for f in device-test/shots/*.jpg; do echo "CAPTURA $(basename $f) $(base64 -w0 $f)"; done
grep -E "ParlaTest|ParlaChat" device-test/logcat.txt
grep -E " E AndroidRuntime: | F (DEBUG|libc) |lmkd|lowmemorykiller|parlalab.*has died|ANR in|Zygote.*signal" device-test/logcat.txt | head -80
[ "$(grep -c "^OK (" device-test/resultado.txt)" = 3 ]
