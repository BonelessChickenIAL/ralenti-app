# Radio FM

> **Aún sin probar en una pantalla real.** Funciona en el simulador. Si la pruebas, cuéntalo en [Issues](../../../issues).

Ralentí maneja la antena del coche a través del programa de radio de fábrica. No necesita internet y guarda las emisoras por su cuenta, así que no se pierden si la radio original las borra.

| Emisoras encontradas | Sonando | Sin internet |
|---|---|---|
| ![](img/c-fmlista.png) | ![](img/c-fm.png) | ![](img/c-fmred.png) |

*Emisoras de ejemplo.*

## Usarla

1. Toca **Radio** y luego **Radio FM**.
2. Toca **Buscar emisoras**. Recorre la banda en un par de minutos.
3. Pon una estrella a las tuyas.

- **⏮ y ⏭** saltan entre tus favoritas.
- **Arrastra el dial** para sintonizar a mano.
- **Buscar otra vez** cambia las encontradas, pero nunca borra las favoritas.

**No desinstales ni desactives la radio de fábrica:** es la que mueve la antena.

## Qué pantallas entiende

| Programa de fábrica | Dónde suele estar |
|---|---|
| `com.hcn.autoradio` | Junsun y otras con MT8163, MT8768 o UIS8581A |
| `com.ts.MainUI` | Junsun y otras con AC8259, 8259P o 8667Q |

Antes de mandar nada, Ralentí solo hace lecturas. Si las respuestas no cuadran, no toca la radio, te lo dice y te deja abrir la de fábrica.

**Para saber cuál lleva la tuya:** mira **Ajustes → Datos de la pantalla**, en «Antena FM» y «Radio de fábrica».
