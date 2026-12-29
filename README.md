# Ralentí

**Un launcher muy ligero para pantallas Android de coche: la música a la izquierda, el mapa a la derecha y nada más.**

Pesa 1,3 MB, funciona desde Android 5 y está pensado para las pantallas baratas que van justas de memoria. Sin cuentas y sin publicidad propia.

![Pantalla principal de día](docs/img/g-principal.png)

> *English: Ralentí is a tiny (1.2 MB) Android Auto-style launcher for cheap Android head units: music on the left, map and turn-by-turn navigation on the right, plus FM radio, internet radio and Bluetooth phone connection. The app and docs are in Spanish.*

## Descargar

1. Baja **[Ralenti.apk](https://github.com/BonelessChickenIAL/ralenti-app/raw/main/descargas/Ralenti.apk)** (versión 1.13, 1,3 MB).
2. Cópialo a un USB y ábrelo desde el explorador de archivos de la pantalla.
3. Sigue la [guía de instalación](docs/instalar.md).

Prepárala con el coche parado.

<sub>SHA-256: `7cfb713fb46930e1f34c84c925767137a14b2aa740253762357783ceb367ab7e`</sub>

## Qué hace

- **Música:** controla Spotify, YouTube Music y otras apps, lo que suena en el móvil por Bluetooth y las canciones de un USB. Al arrancar sigue con lo último que sonaba.
- **Buscador de YouTube Music:** canciones, listas y álbumes desde el propio panel, con tus listas, favoritas y las canciones de lo que suena. Funciona con la app oficial y con las modificadas, como Morphe.
- **Mapa y rutas dentro de la app:** buscador, voz, alternativas, desvíos y vista inclinada. En España avisa de cortes y accidentes de la DGT.
- **Mapa sin internet:** guarda tu zona o una ruta entera.
- **Radio FM con la antena del coche** y emisoras por internet, con favoritas.
- **Conexión con el móvil** por Bluetooth y Wi-Fi al encender el coche.
- **Consumo instantáneo** en las pantallas que comparten ese dato.
- **Se actualiza con un botón** desde Ajustes, y conserva tu configuración.
- **Día y noche automáticos** y cuatro repartos de pantalla.

| De noche | Siguiendo una ruta |
|---|---|
| ![Noche](docs/img/gn-principal.png) | ![Ruta](docs/img/g-guiado.png) |

| Buscando música |
|---|
| ![Buscador de música](docs/img/g-buscar.png) |

*Las capturas salen de un simulador, con una ciudad de prueba.*

## ¿Funcionará en mi pantalla?

El mapa, las rutas, las emisoras por internet y el control de la música usan funciones normales de Android. **La radio FM y el consumo dependen del fabricante** y puede que en tu pantalla no vayan.

Mira la [lista de pantallas compatibles](docs/compatibilidad.md). Si pruebas la tuya, cuéntalo en [Issues](../../issues), funcione o no.

## Documentación

- [Instalar y preparar](docs/instalar.md)
- [Guía de uso](docs/uso.md)
- [Radio FM](docs/radio-fm.md)
- [Pantallas compatibles](docs/compatibilidad.md)
- [Privacidad: qué sale de tu coche y a quién](docs/privacidad.md)
- [Compilar y cómo está hecha](docs/compilar.md)
- [Cambios de cada versión](CHANGELOG.md)

## Seguridad

- Pon el destino antes de salir.
- Comprueba, con el coche parado, que la **cámara trasera** sigue saliendo al meter marcha atrás.
- Las indicaciones y los avisos pueden fallar o llegar tarde. Mandan las señales y la carretera. La app se ofrece sin garantía.

## Licencia

El código es [MIT](LICENSE). Los mapas, los datos, las letras y las bibliotecas tienen sus propias licencias: están en [TERCEROS.md](TERCEROS.md).

Ralentí es un proyecto independiente. No tiene relación con Google, Spotify, Citroën, Junsun ni ningún otro fabricante.
