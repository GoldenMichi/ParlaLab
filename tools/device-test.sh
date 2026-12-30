#!/bin/bash
# Instala la app en el Android conectado, ejecuta DeviceTest y guarda registro y capturas en device-test/
set -u
mkdir -p device-test
./gradlew :app:installDebug :app:installDebugAndroidTest || exit 1
# Los avisos de otras apps del emulador taparían las capturas
adb shell settings put global hide_error_dialogs 1
adb logcat -c
adb shell am instrument -w com.parlalab.app.test/androidx.test.runner.AndroidJUnitRunner | tee device-test/resultado.txt
# La app tal como la abre el usuario
adb shell am start -W -n com.parlalab.app/.MainActivity
sleep 6
adb exec-out screencap -p > device-test/app.png
echo "PROCESO $(adb shell pidof com.parlalab.app)"
echo "CAPTURA app.png $(base64 -w0 device-test/app.png)"
adb logcat -d > device-test/logcat.txt
adb pull /sdcard/Android/data/com.parlalab.app/files/shots device-test/ || true
for f in device-test/shots/*.jpg; do echo "CAPTURA $(basename $f) $(base64 -w0 $f)"; done
grep ParlaTest device-test/logcat.txt
grep -E "FATAL EXCEPTION|AndroidRuntime" -A 15 device-test/logcat.txt | head -60
grep -q "^OK (" device-test/resultado.txt
