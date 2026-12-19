# Evaluación de consumo de energía y plan de contingencia

## 1. Medidas de optimización implementadas

| Dispositivo | Medida | Dónde |
|---|---|---|
| ESP32 | CPU a 80 MHz en vez de 240 MHz | `setCpuFrequencyMhz(CPU_MHZ)` |
| ESP32 | WiFi en *modem-sleep* (la radio duerme entre balizas) | `WiFi.setSleep(true)` |
| ESP32 | Publica solo si hay **cambio relevante** (±0,3 °C, ±2 %HR, ±80 en gas) o cada 60 s (latido) | `leerSensores()` |
| ESP32 | Intervalo de lectura configurable desde la app (5/15/60 s) | comando `INTERVALO` |
| ESP32 | MQTT keep-alive 60 s; lecturas del MQ-2 promediadas sin esperas largas | `mqtt.setKeepAlive(60)` |
| Teléfono | **Sin polling**: MQTT empuja datos; no hay peticiones periódicas | `MqttManager` |
| Teléfono | La conexión existe solo mientras hay pantalla visible (`acquire/release`) | `onStart/onStop` |
| Teléfono | Telemetría con QoS 0 (menos mensajes de confirmación); QoS 1 solo en comandos | `conectarYSuscribir()` |

## 2. Evaluación del consumo (en simulación)
Wokwi no mide corriente, así que el consumo se evalúa por **cantidad de transmisiones** (lo que más gasta) usando el comando `STATUS` (publicados / bytes) tras 10 min de simulación, y se traduce a corriente con valores típicos del datasheet.

| Prueba (10 min en Wokwi) | Configuración | Publicados (`STATUS`) | Bytes |
|---|---|---|---|
| A (base) | Publicar cada lectura, `INTERVALO 5` y valores moviéndose | _anotar_ | _anotar_ |
| B | `INTERVALO 15`, valores estables | _anotar_ | _anotar_ |
| C (final) | `INTERVALO 60`, valores estables (solo latido de 60 s) | _anotar_ | _anotar_ |

Referencia (datasheet ESP32, valores típicos; verifícalos en la hoja de datos): modem-sleep a 80 MHz ≈ 20–25 mA; WiFi RX ≈ 95–100 mA; TX hasta ≈ 240 mA. Menos transmisiones = más tiempo en bajo consumo.
Estimación: corriente promedio ≈ (t_tx · I_tx + t_rx · I_rx + t_sleep · I_sleep) / t_total. Autonomía = capacidad (mAh) / corriente promedio (mA).

En el teléfono: sin polling (MQTT empuja datos) y conexión solo con pantalla visible; en el emulador se puede revisar con *Android Studio → Profiler → Energy / Network*.

## 3. Plan de contingencia y continuidad operativa

| Falla | Detección | Respuesta automática | Recuperación | Evidencia |
|---|---|---|---|---|
| ESP32 sin WiFi (simular con `WIFI OFF`) | `WiFi.status()` | Sigue leyendo; guarda en buffer (120 lecturas); el LED de alarma parpadea si hay gas alto | Reintenta WiFi (2→30 s); al volver, vacía el buffer en orden (`buf:true`) | Serial: `buffer=N` y `(recuperada del buffer)` |
| Broker caído | `mqtt.state()` | Igual que arriba | Reintento MQTT con espera exponencial | Serial `[MQTT] Falló` |
| Teléfono sin Internet | Listener de conexión | Banner 🔴; comandos a cola local; muestra última lectura guardada | Al reconectar publica la cola (descarta comandos con más de 10 min por seguridad) | Dashboard "📥 cola local" |
| ESP32 se apaga | Last Will (`offline`) | La app marca el nodo ⚪ offline | Al encender publica `online` | Dashboard "ESP32 sensores: ⚪" |
| Mensaje manipulado / clave errónea | Etiqueta GCM inválida | Se descarta y se cuenta (`cmdRechazados`) | — | Serial `[SEG] …` |
| Comando repetido (replay) | `ts` fuera de 120 s o `id` ya visto | Se ignora | — | Serial `[SEG] …` |
| Firestore/Internet del PC caído | Excepción al escribir | El puente guarda en `cola_pendiente.jsonl` | Reintento cada 20 s y sincroniza | Consola `[COLA]` |
| Gas alto y nadie mirando la app | `gas >= umbral` | Nodo de actuadores enciende el buzzer solo (`origen: auto`); LED local del sensor | Se apaga al normalizarse | Estado `BUZZER:AUTO` |

**Roles y prioridades**: la seguridad local (alarma) no depende de la nube; la nube/app aportan visibilidad y control remoto. **RTO** objetivo: reconexión < 30 s tras volver el servicio. **RPO**: hasta 120 lecturas (≈ 2 h con latido de 60 s) sin pérdida en el ESP32; la cola de la app guarda hasta 50 comandos.
