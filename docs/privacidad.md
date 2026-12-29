# Privacidad

Ralentí no tiene cuentas, estadísticas ni servidor propio. Tus sitios, emisoras y ajustes se guardan en la pantalla.

Para funcionar, pide datos a estos servicios. Como cualquier página web, todos ven tu dirección IP.

| Servicio | Qué recibe | Cuándo |
|---|---|---|
| OpenFreeMap | Los trozos de mapa que miras, que indican por dónde andas | Al mover el mapa o guardarlo |
| OSRM, routing.openstreetmap.de o CartoCiudad | El origen y el destino | Al calcular una ruta |
| Photon | Lo que escribes y tu posición aproximada (a unos 100 m), para dar antes lo cercano | Al buscar |
| Nominatim | Lo que escribes | Al pulsar **Buscar**, si Photon no encuentra nada |
| DGT | Nada tuyo: se baja la lista de toda España | Con una ruta puesta |
| radio-browser.info y la emisora que elijas | Nada más que la petición | Al abrir la radio por internet |
| gstatic.com y msftconnecttest.com | Nada más que la petición | Para saber si hay internet y qué hora es |
| YouTube Music (Google) | Lo que escribes en el buscador de música, o la lista de la que quieres ver las canciones, sin tu cuenta | Al escribir, al buscar y al abrir las canciones de una lista |
| GitHub | Nada más que la petición | Cada seis horas de uso, para ver si hay versión nueva; cada tres días, para saber si hay que dejar de usar algún servicio; y al actualizar |

## Permisos

| Permiso | Para qué |
|---|---|
| Ubicación | El mapa y las indicaciones |
| Archivos | Tu música guardada |
| Acceso a notificaciones | Android lo exige para controlar la música de otras apps. Ralentí no lee las notificaciones. |
| Bluetooth y Wi-Fi | Conectar con el móvil |
| Mostrarse sobre otras apps | Volver solo al mapa y, si lo activas, tapar YouTube Music mientras se abre |
| Pedir que se quite una app | Optimizar la pantalla. Android pregunta siempre |
| Datos de uso (opcional) | Saber qué apps no abres. No sale de la pantalla |
| Instalar apps | El botón Actualizar. Solo instala Ralentí, con la misma firma |
| Arrancar al encender | Aparecer con el coche |

Puedes comprobarlo todo en el [código](../src).
