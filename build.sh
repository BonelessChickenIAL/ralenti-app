#!/bin/sh
# Compila Ralentí con las herramientas de Android de Ubuntu/Debian:
#   apt install default-jdk-headless aapt apksigner dalvik-exchange zipalign libandroid-23-java proguard-cli
set -e
cd "$(dirname "$0")"
JAR=/usr/lib/android-sdk/platforms/android-23/android.jar
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
rm -rf build && mkdir -p build/gen build/cls build/dex
aapt package -f -m -J build/gen -M AndroidManifest.xml -S res -I $JAR
javac -nowarn -Xlint:-options -source 8 -target 8 -bootclasspath $JAR -cp libs/bcprov.jar:libs/bctls.jar:libs/bcutil.jar -encoding UTF-8 -d build/cls $(find src build/gen -name '*.java')
# Solo entra la parte de Bouncy Castle que se usa (TLS 1.3 para Android 9 y anteriores)
java -jar /usr/share/java/proguard.jar @proguard.txt -libraryjars $JAR >build/proguard.log 2>&1 || { tail -20 build/proguard.log; exit 1; }
dalvik-exchange --dex --min-sdk-version=21 --output=build/dex/classes.dex build/app.jar
aapt package -f -M AndroidManifest.xml -S res -A assets -I $JAR -F build/u.apk
(cd build/dex && aapt add ../u.apk classes.dex >/dev/null)
zipalign -f 4 build/u.apk build/a.apk
# Tu firma: se crea la primera vez. Guárdala y no la publiques: sin ella no podrás actualizar la app instalada.
CLAVE=${RALENTI_CLAVE:-clave.jks}; PASE=${RALENTI_PASE:-ralenti}
[ -f "$CLAVE" ] || keytool -genkeypair -keystore "$CLAVE" -storepass "$PASE" -keypass "$PASE" -alias ralenti -keyalg RSA -keysize 2048 -validity 14000 -dname "CN=Ralenti"
apksigner sign --ks "$CLAVE" --ks-pass "pass:$PASE" --key-pass "pass:$PASE" --min-sdk-version 21 --out Ralenti.apk build/a.apk
apksigner verify --min-sdk-version 21 --verbose Ralenti.apk
ls -l Ralenti.apk
