// ============================================================
//  COPIA ESTE ARCHIVO COMO  secrets.h  (en Wokwi: pestaña "+" > secrets.h) Y COMPLETA TUS DATOS.
//  secrets.h está en .gitignore: NO lo subas a GitHub.
// ============================================================
#pragma once

// ---- WiFi. En Wokwi se usa SIEMPRE la red simulada "Wokwi-GUEST" sin clave ----
#define WIFI_SSID  "Wokwi-GUEST"
#define WIFI_PASS  ""

// ---- Broker MQTT PÚBLICO (TLS, puerto 8883) ----
#define BROKER_HOST "broker.hivemq.com"
#define BROKER_PORT 8883

// ---- Prefijo único de tus topics (el broker es público: nómbralo distinto al de otros) ----
//  Debe ser IGUAL en el ESP32, la app (local.properties) y el puente Python (.env)
#define TOPIC_BASE  "aurahome/rcerda-CAMBIAME"

// ---- Clave AES-128 compartida (32 caracteres hex). Genérala con:  python tools/generar_clave.py ----
#define AES_KEY_HEX "00112233445566778899aabbccddeeff"

// ---- (Opcional) Certificado raíz del broker en PEM para validar TLS.
//  Si lo dejas vacío ("") se usa TLS sin validar certificado, pero el payload
//  igual viaja cifrado con AES-GCM de extremo a extremo (el broker no puede leerlo).
//  Para obtenerlo:  openssl s_client -showcerts -connect broker.hivemq.com:8883
#define BROKER_CA_PEM ""
