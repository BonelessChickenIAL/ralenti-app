#!/usr/bin/env python3
"""Prepara una versión para que el botón «Actualizar» la encuentre. No sube nada.

  ./publicar.py Ralenti.apk "Buscar música desde el panel." --destino ../ralenti-app

Deja en el destino, para subirlos en UN SOLO commit:
  descargas/Ralenti-<versión>.apk   el que baja la app: no se cambia nunca una vez publicado
  descargas/Ralenti.apk             el mismo, con el nombre de siempre, para la web
  version.json                      lo que mira la app
"""
import argparse, hashlib, json, os, pathlib, re, subprocess, sys

AQUI = pathlib.Path(__file__).resolve().parent


def fuera(s):
    sys.exit("NO SE PUBLICA: " + s)


def orden(*a):
    env = {k: v for k, v in os.environ.items() if k not in ("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS")}
    r = subprocess.run(a, capture_output=True, text=True, env=env)
    if r.returncode:
        fuera(a[0] + ": " + (r.stderr or r.stdout).strip()[:400])
    return r.stdout


def escribe(p, b):
    t = p.with_name(p.name + ".tmp")
    t.write_bytes(b)
    t.replace(p)


a = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
a.add_argument("apk")
a.add_argument("notas", help="qué cambia, en una o dos frases (hasta 400 letras)")
a.add_argument("--destino", required=True, help="copia local del repositorio público")
a.add_argument("--firma", default=str(AQUI / "firma.txt"), help="SHA-256 del certificado, o un archivo que lo tenga")
o = a.parse_args()

firma = pathlib.Path(o.firma).read_text() if os.path.isfile(o.firma) else o.firma
firma = re.sub(r"[\s:]", "", firma).lower()
if not re.fullmatch(r"[0-9a-f]{64}", firma):
    fuera("la firma esperada tiene que ser el SHA-256 completo (64 cifras)")

# --min-sdk-version 21: también tiene que valer la firma antigua, la única que miran Android 5 y 6
certs = re.findall(r"certificate SHA-256 digest: ([0-9a-f]{64})", orden("apksigner", "verify", "--min-sdk-version", "21", "--print-certs", o.apk))
if set(certs) != {firma}:
    fuera("el APK lleva otra firma (%s). Con ella nadie podría actualizar." % ", ".join(sorted(set(certs))))

ficha = orden("aapt", "dump", "badging", o.apk)
m = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", ficha, re.M)
sdk = re.search(r"^sdkVersion:'(\d+)'", ficha, re.M)
if not m or not sdk:
    fuera("no se entiende el APK")
paquete, codigo, nombre = m.group(1), int(m.group(2)), m.group(3)
if paquete != "es.ralenti":
    fuera("no es Ralentí, es " + paquete)
if not re.fullmatch(r"[A-Za-z0-9._-]{1,20}", nombre):
    fuera("el nombre de versión no vale para un archivo: " + nombre)
if "android.permission.REQUEST_INSTALL_PACKAGES" not in ficha:
    fuera("a este APK le falta el permiso de instalar: quien lo pusiera no podría volver a actualizar con el botón")
notas = o.notas.strip()
if not notas or len(notas) > 400:
    fuera("las notas tienen que tener entre 1 y 400 letras")

datos = pathlib.Path(o.apk).read_bytes()
sha = hashlib.sha256(datos).hexdigest()
destino = pathlib.Path(o.destino)
if not destino.is_dir():
    fuera("no existe " + str(destino))
ficha_vieja = destino / "version.json"
if ficha_vieja.exists():
    v = json.loads(ficha_vieja.read_text(encoding="utf-8"))
    if v["code"] > codigo or v["code"] == codigo and v["sha256"] != sha:
        fuera("ya está publicada la %s (código %d): sube versionCode y versionName en AndroidManifest.xml" % (v["name"], v["code"]))
fijo = destino / "descargas" / ("Ralenti-%s.apk" % nombre)
if fijo.exists() and fijo.read_bytes() != datos:
    fuera("%s ya existe y es distinto. Un archivo publicado no se cambia: sube la versión." % fijo.name)

fijo.parent.mkdir(exist_ok=True)
if not fijo.exists():
    escribe(fijo, datos)
escribe(fijo.with_name("Ralenti.apk"), datos)
escribe(ficha_vieja, (json.dumps({"code": codigo, "name": nombre, "sha256": sha, "size": len(datos), "minSdk": int(sdk.group(1)),
                                  "apk": "descargas/" + fijo.name, "notes": notas}, ensure_ascii=False, indent=1) + "\n").encode("utf-8"))
print(ficha_vieja.read_text(encoding="utf-8"))
print("Listo en %s. Falta subirlo, los tres en el mismo commit:" % destino)
print("  git add version.json descargas/Ralenti.apk descargas/%s" % fijo.name)
print("Deja también el APK de la versión anterior: puede quedar quien aún lea el version.json de hace cinco minutos.")
