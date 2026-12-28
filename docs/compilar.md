# Compilar y cómo está hecha

## Compilar

En Ubuntu o Debian, sin Android Studio ni Gradle:

```sh
sudo apt install default-jdk-headless aapt apksigner dalvik-exchange zipalign libandroid-23-java proguard-cli
./build.sh
```

Sale `Ralenti.apk`.

La primera vez se crea tu firma, `clave.jks`. **Guárdala y no la publiques:** sin ella no podrás instalar versiones nuevas encima de la anterior. Para usar otra:

```sh
RALENTI_CLAVE=/ruta/mi.jks RALENTI_PASE=mi-contraseña ./build.sh
```

Una app compilada por ti no se puede instalar encima de la descargada, porque la firma es distinta. Desinstala antes la otra.

## Cómo está hecha

Java sin bibliotecas de interfaz: cada panel es una vista que se dibuja entera. Por eso pesa y gasta tan poco.

| Carpeta | Qué hay |
|---|---|
| `src/es/ralenti` | `Controller` une todo; `Http` y `Tls` son la red; `Tunes` busca música y `Updater` actualiza |
| `…/ui` | Los paneles: música, mapa, barra lateral y listas |
| `…/map` | Mapa vectorial, mapa guardado, rutas y tráfico |
| `…/media` | Reproductor, control de otras apps, radio por internet (`Radio`), FM (`Fm`) y YouTube Music (`Ytm`, `YtPlay`, `YtLib`) |
| `…/car` | GPS e indicaciones, Bluetooth, apps de la pantalla y consumo (`CarBox`) |
| `assets` | Letra, certificados y pueblos de España |

- **TLS 1.3 propio:** los servidores de rutas ya no aceptan otra cosa, y Android 9 y anteriores no lo traen.
- **Certificados incluidos:** faltan en las pantallas antiguas.
- **Pueblos:** `assets/lugares.txt` se genera con `tools_lugares.py`.

## Añadir una radio FM nueva

En `Fm.java`, cada familia es una clase `Tuner` con las mismas órdenes: leer la frecuencia, sintonizar, buscar, sonar y callar.

`check()` solo puede hacer lecturas. Si algo no cuadra, tiene que fallar sin mandar nada: al otro lado hay un coche de verdad.

## Colaborar

Los avisos de fallos y las propuestas son bienvenidos en [Issues](../../../issues). Prueba siempre con el coche parado.

## Publicar una versión

1. Sube `versionCode` y `versionName` en `AndroidManifest.xml` y compila con tu firma.
2. Ejecuta `./publicar.py Ralenti.apk "Qué cambia" --destino .`
3. Sube en un solo commit `version.json` y los dos archivos de `descargas/`.

El botón Actualizar lee `version.json` y baja el APK que lleva la versión en el nombre. Ese archivo no se cambia nunca una vez publicado. Antes de instalar comprueba el tamaño, el SHA-256, que la versión sea mayor y que la firma sea la misma.

Si haces tu propia versión, cambia `REPO` en `Http.java` y pon tu firma en `firma.txt`. Con `REPO` vacío, el botón no sale.
