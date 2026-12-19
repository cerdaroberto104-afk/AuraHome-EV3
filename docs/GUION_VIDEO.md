# Guion del video demostrativo – Unidad 3 (máx. ~10 min)

Herramientas: OBS Studio o grabación de pantalla con 4 ventanas visibles: Wokwi (circuito + Serial), Android Studio con el emulador (o scrcpy del celular), consola del puente y Firebase Console.

| Min | Escena | Qué decir / mostrar |
|---|---|---|
| 0:00 | Presentación | Nombre, ramo, objetivo: unificar U1 + U2 con comunicación segura bidireccional (todo simulado). |
| 0:30 | Arquitectura | Diagrama del README: Wokwi → MQTT/TLS → broker público → puente → Firestore → app. |
| 1:30 | Circuito simulado | Wokwi: ESP32, DHT22, sensor de gas, relé (LED), buzzer, servo. Serial: `[SENSOR]` y `[TX]`. |
| 2:30 | Seguridad (3.1.1.1 / .2 / 4.11 / 4.12) | Cliente web de HiveMQ (WebSocket Client) suscrito a `aurahome/#`: se ve **texto cifrado**. Cambiar un carácter de la clave en Wokwi → `[SEG] Mensaje descartado`. Mostrar `.gitignore` y reglas de Firestore. |
| 3:30 | Recepción en la app (3.1.2.6) | Login → Dashboard en vivo. En Wokwi cambiar temperatura/humedad del DHT22; subir el gas → 🚨 y buzzer automático. |
| 5:00 | Envío de instrucciones (3.1.2.5 / 3.1.3.9) | Relé (LED), servo abrir/cerrar, buzzer desde la app; "ESP32 confirmó…" y `[CMD:mqtt]` en el Serial. Escribir `RELE OFF` en el Serial (`[CMD:serial]`). |
| 6:00 | Falla de la app (3.1.1.3 / 3.1.2.7) | Modo avión → pulsar 2 comandos → "📥 2 en cola" → desactivar modo avión → se ejecutan y aparecen en Firestore (`comandos`). |
| 7:00 | Falla del ESP32 (3.1.1.4 / 3.1.3.8 / 4.13) | Serial: `WIFI OFF`, mover sensores y esperar 1–2 lecturas (`buffer=N`, LED de alarma). `WIFI ON`: `(recuperada del buffer)` y el historial con ⏪. |
| 8:00 | Base de datos no estructurada | Firebase Console: `telemetria`, `comandos`, `estado`, `nodos`. En la app: "Rescatar historial". |
| 8:45 | Energía (3.1.3.10) | `STATUS` en el Serial, tabla de publicaciones por configuración y medidas aplicadas (80 MHz, modem-sleep, publicar por cambios, sin polling). |
| 9:30 | Cierre y ajustes (3.1.4.14) | Qué corregiste desde la retroalimentación de U1/U2 y link a GitHub. |

Consejos: ensaya una vez; deja correr la simulación ≥ 10 s antes de grabar; zoom al Serial; sube el video como **No listado** en YouTube.
