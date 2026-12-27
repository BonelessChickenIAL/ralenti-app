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
| GitHub | Nada más que la petición | Cada tres días, para saber si hay que dejar de usar algún servicio |

## Permisos

| Permiso | Para qué |
|---|---|
| Ubicación | El mapa y las indicaciones |
| Archivos | Tu música guardada |
| Acceso a notificaciones | Android lo exige para controlar la música de otras apps. Ralentí no lee las notificaciones. |
| Bluetooth y Wi-Fi | Conectar con el móvil |
| Mostrarse sobre otras apps | Volver solo al mapa |
| Arrancar al encender | Aparecer con el coche |

Puedes comprobarlo todo en el [código](../src).
