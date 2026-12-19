# AuraHome – Evaluación Sumativa Unidad 3 (TI3042) · 100 % simulada
**Aplicaciones Móviles para IoT · INACAP Curicó · Autor: Roberto Carlos Cerda Flores · Docente: Rodrigo Hernán Orellana Núñez**

Unifica la Unidad 1 (ESP32 con sensores y actuadores) y la Unidad 2 (app Android) con comunicación **bidireccional, cifrada y tolerante a fallas**.
Todo el hardware es simulado en **Wokwi** (DHT22, sensor de gas MQ-2, relé, buzzer, servo); la app corre en **Android Studio** (emulador o celular).

## Arquitectura (la que pide la guía)

```
 ESP32 en Wokwi ── MQTT/TLS 8883 ──► Broker PÚBLICO (HiveMQ) ──┬──► Puente Python ──► Firestore (BD NO estructurada)
 (DHT22, gas, relé,      payload AES-128-GCM                    │                          │
  buzzer, servo)  ◄──────────── comandos cifrados ◄─────────────┴── App Android ◄─────────┘ historial (HTTPS + Firebase Auth)
```

| Flujo | Topic | Dirección |
|---|---|---|
| Lecturas de sensores | `<BASE>/telemetria` | ESP32 → broker → App y puente |
| Instrucciones a actuadores / config | `<BASE>/comando` | App → broker → ESP32 (y puente) |
| Confirmación de ejecución | `<BASE>/estado` | ESP32 → broker → App y puente |
| Presencia (Last Will) | `<BASE>/lwt/<nodo>` | ESP32 → broker → App y puente |

* **Sin IPs locales**: Wokwi, la app y el puente se encuentran en el broker público por Internet.
* **Seguridad**: TLS (8883) + AES-128-GCM de extremo a extremo (el broker público solo ve texto cifrado) + Firebase Auth + reglas Firestore de solo lectura.
* **Tolerancia a fallas**: reconexión con espera exponencial en ESP32/app/puente, buffer de 120 lecturas en el ESP32, cola de comandos en la app, cola local en el puente.

## Estructura
```
esp32/aurahome_esp32/   firmware (config.h, secrets.example.h, .ino)
esp32/wokwi/            diagram.json + libraries.txt (circuito simulado)
puente/                 puente MQTT → Firestore (Python)
android/                proyecto Android (reemplaza archivos de tu HomeSecurity)
firebase/               firestore.rules + guía de configuración
docs/                   checklist de la rúbrica, energía y contingencia, guion del video
tools/generar_clave.py  genera clave AES y prefijo de topics
```

## Puesta en marcha (≈ 30 min la primera vez)

### 1) Claves y Firebase
1. `python tools/generar_clave.py` → copia `AES_KEY_HEX` y `TOPIC_BASE`.
2. Sigue `firebase/CONFIGURAR_FIREBASE.md` (proyecto, Firestore, usuario, API key, clave de servicio).

### 2) Puente (en tu PC)
```bash
cd puente
pip install -r requirements.txt
copy .env.example .env      # completa TOPIC_BASE y AES_KEY_HEX; deja serviceAccountKey.json en esta carpeta
python puente_mqtt_firestore.py
```

### 3) ESP32 en Wokwi
1. wokwi.com → *New Project → ESP32* → pega `aurahome_esp32.ino`.
2. Crea los archivos `config.h` y `secrets.h` con el botón **+** (copia el contenido de `config.h` y de `secrets.example.h`; en `secrets.h` pon tu `TOPIC_BASE` y `AES_KEY_HEX`). `config.h` ya viene con `HAS_SENSORS 1` y `HAS_ACTUATORS 1`.
3. Reemplaza `diagram.json` y `libraries.txt` por los de `esp32/wokwi/`. Pulsa ▶ y espera `[MQTT] Conectado`.
4. Interacción: haz clic en el **DHT22** para cambiar temperatura/humedad y en el **sensor de gas** para subir los ppm (si no salta la alarma, baja el umbral con `UMBRAL 1500` en el Serial).

### 4) App Android (Android Studio)
1. Copia al proyecto HomeSecurity: `build.gradle.kts` (raíz y `app/`), `settings.gradle.kts`, `AndroidManifest.xml`, todo `java/…/*.kt` y `res/layout/*.xml`.
2. Agrega a `local.properties` las líneas de `android/local.properties.example`.
3. *Sync Project with Gradle Files* → Run en el emulador (con Internet) o en tu celular. Inicia sesión con el usuario creado en Firebase.
   Importante: el reloj del emulador/celular debe estar en hora automática (los comandos tienen ventana anti-replay de 120 s).

### 5) Prueba rápida
* Serial de Wokwi: `[SENSOR] …` y `[TX] seq=…` cuando hay cambios (o cada 60 s).
* Dashboard: temperatura/humedad/gas llegan solos; subir el gas en Wokwi dispara 🚨 y el buzzer automático.
* Control: relé / buzzer / servo → se ve el LED, el sonido y el servo en Wokwi y la confirmación "ESP32 confirmó…".
* Consola del puente: `[TELE]`, `[CMD ]`, `[ESTADO]`; en Firebase aparecen `telemetria`, `comandos`, `estado`, `nodos`.

## Consola serial de Wokwi (mismas instrucciones que por MQTT)
`RELE ON|OFF` · `BUZZER ON|OFF` · `SERVO ABRIR|CERRAR` · `INTERVALO 5-300` · `UMBRAL 500-4000` · `STATUS` · `AYUDA`
Para probar fallas: `WIFI OFF` (corta la red del ESP32; sigue leyendo y guarda en el buffer) y `WIFI ON` (reconecta y vacía el buffer).

## Problemas frecuentes
| Síntoma | Causa probable |
|---|---|
| `[SEG] Mensaje descartado` | `AES_KEY_HEX` o `TOPIC_BASE` distintos entre Wokwi / app / puente |
| `[SEG] Comando fuera de ventana` | Hora del emulador/celular desajustada |
| App: "🔴 Sin conexión" | `TOPIC_BASE`/`AES_KEY_HEX` vacíos en `local.properties` o emulador sin Internet |
| Firestore HTTP 403 | Reglas no publicadas o sesión sin token (cierra sesión y entra de nuevo) |
| Wokwi: `[DHT22] Lectura inválida` | Falta la librería "DHT sensor library" en `libraries.txt` o SDA no está en D4 |
| Wokwi no conecta MQTT | Usa `Wokwi-GUEST` sin clave; la primera conexión TLS puede tardar unos segundos |

> **No subas a GitHub**: `secrets.h`, `.env`, `serviceAccountKey.json`, `local.properties` (ya están en `.gitignore`).
