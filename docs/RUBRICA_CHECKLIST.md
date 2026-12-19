# Checklist de la escala de apreciación – Unidad 3

Dónde está cada indicador en el código y qué mostrar en el video.

| # | Indicador | Dónde se cumple | Qué mostrar |
|---|---|---|---|
| 3.1.1.1 | Envío de información segura | TLS 8883 (`MqttManager.kt`, `net` en `.ino`), AES-128-GCM (`CryptoManager.kt`, `cifrar()`), HTTPS-only a Firebase (`CloudRepo.kt`), `usesCleartextTraffic=false` | Cliente web del broker (HiveMQ) mostrando que el payload es texto cifrado |
| 3.1.1.2 | Integridad de datos | Etiqueta GCM + topic como AAD; `ts` + `id` anti-replay en comandos (`alMensaje`) | Alterar clave/payload → Serial: `[SEG] Mensaje descartado` |
| 3.1.1.3 | Reconexión automática | ESP32: `asegurarWifi/asegurarMqtt` (espera 1→30 s). App: bucle en `MqttManager.iniciar`. Puente: `reconnect_delay_set` | `WIFI OFF` / `WIFI ON` en el Serial de Wokwi y modo avión en el teléfono/emulador |
| 3.1.1.4 | Almacenamiento temporal móvil y microcontrolador | App: `LocalStore` (cola de comandos + última telemetría). ESP32: buffer circular de 120 lecturas | Contador `buffer=N` en el Serial (tras `WIFI OFF`) y "📥 cola local" en la app |
| 3.1.2.5 | Envía instrucciones desde la app | `MqttManager.enviarComando` → topic `comando` (mismas instrucciones que la consola serial) | Switch del relé y botones del servo |
| 3.1.2.6 | Recibe en la app | `onTelemetria`, `onEstado`, `onNodo` | Dashboard en vivo y "ESP32 confirmó…" |
| 3.1.2.7 | Almacenamiento temporal en la app → sincroniza con almacenamiento externo | Cola local → al reconectar se publica → el puente lo guarda en Firestore (`comandos`) | Modo avión, pulsar 2 comandos, desactivar modo avión |
| 3.1.3.8 | Micro envía instrucciones | `drenarBuffer()` publica telemetría; `publicarEstado()` confirma | Líneas `[TX] seq=…` en el Serial |
| 3.1.3.9 | Micro recibe instrucciones | `alMensaje()` (MQTT) y `leerSerial()` (consola) | `[CMD:mqtt] RELE ON -> OK` y `[CMD:serial] …` |
| 3.1.3.10 | Consumo de energía | Ver `docs/ENERGIA_Y_CONTINGENCIA.md` | Comando `STATUS` + tabla de mediciones |
| 3.1.4.11 | Conexión según ISO de seguridad | Ver tabla ISO abajo | Diapositiva/tabla en el video |
| 3.1.4.12 | Protección de datos personales | Payload sin datos personales (solo variables ambientales); contraseña con PBKDF2 local y nunca en claro; secretos fuera del repositorio; reglas Firestore | Mostrar `.gitignore` y reglas |
| 3.1.4.13 | Plan de contingencia | `docs/ENERGIA_Y_CONTINGENCIA.md` + alarma local (LED) + buffers + cola | Demo de caída y recuperación |
| 3.1.4.14 | Explicación en video y ajustes finales | `docs/GUION_VIDEO.md` | — |

## Controles ISO/IEC 27001 (Anexo A) aplicados
| Control | Implementación |
|---|---|
| A.5.15 / A.8.5 Control de acceso y autenticación | Firebase Auth; Dashboard y Control exigen sesión |
| A.8.24 Uso de criptografía | TLS + AES-128-GCM; PBKDF2-HMAC-SHA256 (120 000 iteraciones) para el acceso sin conexión |
| A.8.20 / A.8.21 Seguridad de redes | Solo puerto 8883 (TLS) y HTTPS; Firestore sin escritura desde clientes |
| A.8.15 Registro | Colecciones `comandos`, `telemetria`, `estado` en Firestore; log serial del ESP32 |
| A.8.13 / A.8.14 Respaldo y redundancia | Buffer ESP32, cola app, cola del puente, Firestore |
| A.5.30 Continuidad TIC | Plan de contingencia (docs) |
| A.5.34 Privacidad y datos personales | Minimización: no se transmite ningún dato personal |
| A.8.4 / A.8.9 Gestión de secretos | `secrets.h`, `.env`, `local.properties`, `serviceAccountKey.json` fuera de Git |

## Nota sobre "comunicación serial"
La guía menciona comunicación serial y, en el Paso 5, indica el flujo MQTT con broker público. Se implementó **la misma gramática de instrucciones** por dos canales: consola serial del ESP32 (USB) y MQTT inalámbrico desde la app. Confirma con el docente si exige además un enlace serial físico (USB-OTG / Bluetooth Serial) entre el teléfono y la placa.
