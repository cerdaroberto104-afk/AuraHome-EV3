/*
 * AuraHome - Firmware ESP32  (TI3042 Unidad 3)
 * Autor: Roberto Carlos Cerda Flores
 *
 * Flujo:  ESP32 --MQTT/TLS (AES-128-GCM)--> broker público --> puente Python --> Firestore --> App
 *         App   --MQTT/TLS (AES-128-GCM)--> broker público --> ESP32 (comandos)
 *
 * Librerías (Administrar bibliotecas):  PubSubClient, ArduinoJson (v7.x),
 *   DHT sensor library + Adafruit Unified Sensor, ESP32Servo
 *
 * Consola serial (115200 baud) - mismas instrucciones que llegan por MQTT:
 *   RELE ON|OFF   BUZZER ON|OFF   SERVO ABRIR|CERRAR
 *   INTERVALO <5-300 seg>   UMBRAL <500-4000>   STATUS   AYUDA
 *   WIFI OFF|ON   (simula una caída de red para probar buffer y reconexión)
 */
#include <WiFi.h>
#include <WiFiClientSecure.h>
#include <PubSubClient.h>
#include <ArduinoJson.h>
#include <Preferences.h>
#include <time.h>
#include "esp_system.h"
#include "esp_random.h"
#include "mbedtls/gcm.h"
#include "mbedtls/base64.h"

#include "config.h"
#include "secrets.h"

#if HAS_SENSORS
  #include <DHT.h>
  DHT dht(PIN_DHT, DHT22);
#endif
#if HAS_ACTUATORS
  #include <ESP32Servo.h>
  Servo servo;
#endif

// ============================================================
//  Variables globales
// ============================================================
WiFiClientSecure net;
PubSubClient     mqtt(net);
Preferences      prefs;

uint8_t AES_KEY[16];
String  T_TELE, T_CMD, T_ESTADO, T_LWT;

// --- Reconexión con espera exponencial (no bloqueante) ---
unsigned long lastWifiTry = 0, wifiBackoff = 2000;
unsigned long lastMqttTry = 0, mqttBackoff = 1000;
bool          ntpIniciado = false;
bool          redSimuladaCaida = false;   // true = prueba de falla (comando serial WIFI OFF)

// --- Estado de actuadores ---
bool   releOn = false, buzzerOn = false, buzzerAuto = false;
String servoPos = "CERRADO";
String ultimoCmd = "-";

// --- Sensores / telemetría ---
struct Lectura { uint32_t ts; float t; float h; int gas; bool alarma; uint16_t seq; };
Lectura  buf[BUFFER_MAX];            // buffer circular (almacenamiento temporal)
int      bufHead = 0, bufCount = 0;
uint32_t bufDescartadas = 0;
uint16_t seqGlobal = 0;

unsigned long intervaloLecturaMs = INTERVALO_LECTURA_MS;
int           gasUmbral          = GAS_UMBRAL_DEF;
unsigned long lastLectura = 0, lastPublicada = 0, lastDrain = 0, lastLedToggle = 0;
float lastT = -1000, lastH = -1000; int lastGas = -1000; bool lastAlarma = false;
bool  alarmaActiva = false;

// --- Estadísticas para evaluar consumo ---
uint32_t txCount = 0, txBytes = 0, rxCount = 0, wifiReconex = 0, mqttReconex = 0, cmdRechazados = 0;

// --- Anti-replay: últimos IDs de comando ---
String idsRecientes[8]; int idsPos = 0;

// ============================================================
//  Utilidades
// ============================================================
uint32_t ahoraEpoch() {
  time_t n = time(nullptr);
  return (n > 1700000000) ? (uint32_t)n : 0;      // 0 = aún sin hora NTP
}

void hexAClave(const char* hex, uint8_t* out, size_t n) {
  for (size_t i = 0; i < n; i++) {
    char b[3] = { hex[2 * i], hex[2 * i + 1], 0 };
    out[i] = (uint8_t)strtoul(b, nullptr, 16);
  }
}

// ============================================================
//  Cifrado AES-128-GCM  (confidencialidad + integridad)
//  Formato del payload MQTT:  Base64( IV[12] | CIFRADO | TAG[16] )
//  El topic se usa como dato autenticado adicional (AAD).
// ============================================================
bool cifrar(const String& topic, const String& plano, String& salidaB64) {
  size_t n = plano.length();
  uint8_t* tmp = (uint8_t*)malloc(12 + n + 16);
  if (!tmp) return false;
  esp_fill_random(tmp, 12);                                    // IV aleatorio

  mbedtls_gcm_context ctx;
  mbedtls_gcm_init(&ctx);
  int rc = mbedtls_gcm_setkey(&ctx, MBEDTLS_CIPHER_ID_AES, AES_KEY, 128);
  if (rc == 0) {
    rc = mbedtls_gcm_crypt_and_tag(&ctx, MBEDTLS_GCM_ENCRYPT, n,
                                   tmp, 12,
                                   (const uint8_t*)topic.c_str(), topic.length(),
                                   (const uint8_t*)plano.c_str(), tmp + 12,
                                   16, tmp + 12 + n);
  }
  mbedtls_gcm_free(&ctx);
  if (rc != 0) { free(tmp); return false; }

  size_t total = 12 + n + 16, olen = 0;
  size_t cap = ((total + 2) / 3) * 4 + 4;
  uint8_t* b64 = (uint8_t*)malloc(cap);
  if (!b64) { free(tmp); return false; }
  rc = mbedtls_base64_encode(b64, cap, &olen, tmp, total);
  if (rc == 0) salidaB64 = String((char*)b64).substring(0, olen);
  free(tmp); free(b64);
  return rc == 0;
}

bool descifrar(const String& topic, const String& b64, String& plano) {
  size_t cap = b64.length(), olen = 0;
  uint8_t* raw = (uint8_t*)malloc(cap + 4);
  if (!raw) return false;
  int rc = mbedtls_base64_decode(raw, cap + 4, &olen, (const uint8_t*)b64.c_str(), b64.length());
  if (rc != 0 || olen < 12 + 16) { free(raw); return false; }

  size_t n = olen - 12 - 16;
  uint8_t* out = (uint8_t*)malloc(n + 1);
  if (!out) { free(raw); return false; }

  mbedtls_gcm_context ctx;
  mbedtls_gcm_init(&ctx);
  rc = mbedtls_gcm_setkey(&ctx, MBEDTLS_CIPHER_ID_AES, AES_KEY, 128);
  if (rc == 0) {
    // si la etiqueta GCM no coincide (dato alterado o clave distinta) devuelve error
    rc = mbedtls_gcm_auth_decrypt(&ctx, n, raw, 12,
                                  (const uint8_t*)topic.c_str(), topic.length(),
                                  raw + 12 + n, 16,
                                  raw + 12, out);
  }
  mbedtls_gcm_free(&ctx);
  if (rc == 0) { out[n] = 0; plano = String((char*)out); }
  free(raw); free(out);
  return rc == 0;
}

bool publicarCifrado(const String& topic, const String& json, bool retener) {
  if (!mqtt.connected()) return false;
  String b64;
  if (!cifrar(topic, json, b64)) return false;
  bool ok = mqtt.publish(topic.c_str(), b64.c_str(), retener);
  if (ok) { txCount++; txBytes += b64.length(); }
  return ok;
}

// ============================================================
//  Estado de actuadores -> se informa a la app
// ============================================================
void publicarEstado(const char* origen) {
  JsonDocument d;
  d["nodo"]   = NODE_NAME;
  d["rele"]   = releOn;
  d["buzzer"] = buzzerOn;
  d["servo"]  = servoPos;
  d["ult"]    = ultimoCmd;
  d["org"]    = origen;
  d["ts"]     = ahoraEpoch();
  String s; serializeJson(d, s);
  publicarCifrado(T_ESTADO, s, true);
}

// ============================================================
//  Ejecución de instrucciones (idéntica para SERIAL y MQTT)
//  Devuelve true si el comando era para este nodo y se ejecutó.
// ============================================================
bool procesarComando(String dev, String val, const char* origen) {
  dev.trim(); dev.toUpperCase(); val.trim(); val.toUpperCase();
  bool hecho = false;

#if HAS_ACTUATORS
  if (dev == "RELE") {
    releOn = (val == "ON");
    digitalWrite(PIN_RELE, (releOn == (bool)RELE_ACTIVO_ALTO) ? HIGH : LOW);
    hecho = true;
  } else if (dev == "BUZZER") {
    buzzerOn = (val == "ON"); buzzerAuto = false;
    digitalWrite(PIN_BUZZER, buzzerOn ? HIGH : LOW);
    hecho = true;
  } else if (dev == "SERVO") {
    if (val == "ABRIR")  { servo.write(90); servoPos = "ABIERTO"; hecho = true; }
    if (val == "CERRAR") { servo.write(0);  servoPos = "CERRADO"; hecho = true; }
  }
#endif
#if HAS_SENSORS
  if (dev == "INTERVALO") {
    long s = val.toInt();
    if (s >= 5 && s <= 300) {
      intervaloLecturaMs = (unsigned long)s * 1000UL;
      prefs.putULong("interv", intervaloLecturaMs);
      hecho = true;
    }
  } else if (dev == "UMBRAL") {
    long u = val.toInt();
    if (u >= 500 && u <= 4000) { gasUmbral = (int)u; prefs.putInt("umbral", gasUmbral); hecho = true; }
  }
#endif

  if (hecho) {
    ultimoCmd = dev + ":" + val;
    Serial.printf("[CMD:%s] %s %s -> OK\n", origen, dev.c_str(), val.c_str());
    publicarEstado(origen);
  }
  return hecho;
}

// ============================================================
//  Recepción MQTT (comandos de la app / telemetría para alarma automática)
// ============================================================
void alMensaje(char* topic, byte* payload, unsigned int len) {
  rxCount++;
  String t(topic), b64;
  b64.reserve(len + 1);
  for (unsigned int i = 0; i < len; i++) b64 += (char)payload[i];

  String plano;
  if (!descifrar(t, b64, plano)) {            // integridad / autenticidad fallida
    cmdRechazados++;
    Serial.println("[SEG] Mensaje descartado: no se pudo autenticar (AES-GCM)");
    return;
  }
  JsonDocument d;
  if (deserializeJson(d, plano)) { Serial.println("[SEG] JSON inválido"); return; }

  if (t == T_CMD) {
    // 1) ventana de tiempo (anti-replay)
    uint32_t ahora = ahoraEpoch();
    uint32_t ts = d["ts"] | 0;
    if (ahora == 0 || ts == 0 || (uint32_t)abs((long)ahora - (long)ts) > CMD_VENTANA_SEG) {
      cmdRechazados++;
      Serial.println("[SEG] Comando fuera de ventana de tiempo -> rechazado");
      return;
    }
    // 2) id repetido
    String id = d["id"] | "";
    for (int i = 0; i < 8; i++) if (id.length() && idsRecientes[i] == id) { Serial.println("[SEG] Comando repetido -> ignorado"); return; }
    idsRecientes[idsPos] = id; idsPos = (idsPos + 1) % 8;

    procesarComando(d["d"] | "", d["v"] | "", "mqtt");
  }
#if HAS_ACTUATORS
  else if (t == T_TELE) {
    // Alarma automática: el nodo de actuadores reacciona solo si el sensor reporta gas alto
    bool buf_ = d["buf"] | false;
    uint32_t ts = d["ts"] | 0, ahora = ahoraEpoch();
    if (!buf_ && ts && ahora && (ahora - ts) < CMD_VENTANA_SEG) {
      bool alarma = d["alarm"] | false;
      if (alarma && !buzzerOn)            { buzzerOn = true; buzzerAuto = true; digitalWrite(PIN_BUZZER, HIGH); ultimoCmd = "BUZZER:AUTO"; publicarEstado("auto"); }
      else if (!alarma && buzzerAuto)     { buzzerOn = false; buzzerAuto = false; digitalWrite(PIN_BUZZER, LOW); ultimoCmd = "BUZZER:AUTO-OFF"; publicarEstado("auto"); }
    }
  }
#endif
}

// ============================================================
//  Conectividad (reconexión automática, sin bloquear el loop)
// ============================================================
void asegurarWifi() {
  if (redSimuladaCaida) return;                       // falla simulada: no reconectar
  if (WiFi.status() == WL_CONNECTED) {
    wifiBackoff = 2000;
    if (!ntpIniciado) {
      configTime(0, 0, "pool.ntp.org", "time.google.com");   // hora UTC para marcar lecturas
      ntpIniciado = true;
      Serial.printf("[WiFi] Conectado. IP: %s  RSSI: %d dBm\n", WiFi.localIP().toString().c_str(), WiFi.RSSI());
    }
    return;
  }
  if (millis() - lastWifiTry < wifiBackoff) return;
  lastWifiTry = millis();
  wifiReconex++;
  Serial.printf("[WiFi] Sin conexión. Reintentando (espera %lus)...\n", wifiBackoff / 1000);
  WiFi.disconnect();
  WiFi.begin(WIFI_SSID, WIFI_PASS);
  wifiBackoff = min(wifiBackoff * 2, 30000UL);              // 2,4,8,16,30,30...
}

void asegurarMqtt() {
  if (redSimuladaCaida) return;
  if (WiFi.status() != WL_CONNECTED || mqtt.connected()) return;
  if (ahoraEpoch() == 0) return;                              // esperar hora NTP (necesaria para anti-replay)
  if (millis() - lastMqttTry < mqttBackoff) return;
  lastMqttTry = millis();

  String cid = String("aurahome-") + NODE_NAME + "-" + String((uint32_t)ESP.getEfuseMac(), HEX);
  Serial.printf("[MQTT] Conectando a %s:%d ...\n", BROKER_HOST, BROKER_PORT);
  // Last Will: si el ESP32 se cae, el broker publica "offline" (retenido)
  if (mqtt.connect(cid.c_str(), nullptr, nullptr, T_LWT.c_str(), 1, true, "offline")) {
    mqttReconex++;
    mqttBackoff = 1000;
    mqtt.publish(T_LWT.c_str(), "online", true);
    mqtt.subscribe(T_CMD.c_str(), 1);
#if HAS_ACTUATORS
    mqtt.subscribe(T_TELE.c_str(), 0);
#endif
    Serial.printf("[MQTT] Conectado. Buffer pendiente: %d lecturas\n", bufCount);
    publicarEstado("conexion");
  } else {
    Serial.printf("[MQTT] Falló (rc=%d). Próximo intento en %lus\n", mqtt.state(), min(mqttBackoff * 2, 30000UL) / 1000);
    mqttBackoff = min(mqttBackoff * 2, 30000UL);
  }
}

// ============================================================
//  Sensores + buffer temporal (almacenamiento sin conexión)
// ============================================================
#if HAS_SENSORS
void bufferPush(const Lectura& r) {
  if (bufCount == BUFFER_MAX) {                 // lleno: se descarta la más antigua
    bufHead = (bufHead + 1) % BUFFER_MAX; bufCount--; bufDescartadas++;
  }
  buf[(bufHead + bufCount) % BUFFER_MAX] = r;
  bufCount++;
}

void leerSensores() {
  float h = dht.readHumidity();
  float t = dht.readTemperature();
  long suma = 0;
  for (int i = 0; i < 8; i++) { suma += analogRead(PIN_MQ2); delay(2); }   // promedio: reduce ruido
  int gas = suma / 8;

  if (isnan(t) || isnan(h)) { Serial.println("[DHT22] Lectura inválida, se omite"); return; }

  bool calentando = millis() < MQ2_CALENTAMIENTO_MS;
  alarmaActiva = (!calentando && gas >= gasUmbral);

  bool cambio = fabs(t - lastT) >= DELTA_TEMP || fabs(h - lastH) >= DELTA_HUM ||
                abs(gas - lastGas) >= DELTA_GAS || alarmaActiva != lastAlarma;
  bool latido = (millis() - lastPublicada) >= HEARTBEAT_MS;

  // Solo se guarda/envía si hay cambio relevante o toca el "latido" -> menos radio = menos energía
  if (cambio || latido || alarmaActiva) {
    Lectura r = { ahoraEpoch(), t, h, gas, alarmaActiva, seqGlobal++ };
    bufferPush(r);
    lastT = t; lastH = h; lastGas = gas; lastAlarma = alarmaActiva;
    lastPublicada = millis();
  }
  Serial.printf("[SENSOR] T=%.1f°C H=%.0f%% Gas=%d %s%s | buffer=%d\n", t, h, gas,
                alarmaActiva ? "¡ALARMA! " : "", calentando ? "(MQ-2 calentando)" : "", bufCount);
}

// Vacía el buffer (más antiguo primero) cuando hay conexión. Una lectura por vuelta.
void drenarBuffer() {
  if (bufCount == 0 || !mqtt.connected()) return;
  if (millis() - lastDrain < 150) return;
  lastDrain = millis();

  Lectura r = buf[bufHead];
  JsonDocument d;
  d["t"] = ((int)(r.t * 10)) / 10.0;
  d["h"] = ((int)(r.h * 10)) / 10.0;
  d["gas"] = r.gas;
  d["alarm"] = r.alarma;
  d["ts"] = r.ts;
  d["seq"] = r.seq;
  d["buf"] = (ahoraEpoch() - r.ts) > 30;            // true = lectura guardada mientras no había conexión
  d["rssi"] = WiFi.RSSI();
  String s; serializeJson(d, s);

  if (publicarCifrado(T_TELE, s, true)) {
    Serial.printf("[TX] seq=%u ts=%u %s\n", r.seq, r.ts, (bool)d["buf"] ? "(recuperada del buffer)" : "");
    bufHead = (bufHead + 1) % BUFFER_MAX; bufCount--;
  }
}
#endif

// ============================================================
//  Consola serial: mismas instrucciones que por MQTT
// ============================================================
void imprimirStatus() {
  Serial.println("---------- STATUS ----------");
  Serial.printf("Nodo: %s | Uptime: %lus | CPU: %d MHz\n", NODE_NAME, millis() / 1000, getCpuFrequencyMhz());
  Serial.printf("WiFi: %s (reconexiones: %u) | MQTT: %s (conexiones: %u)\n",
                WiFi.status() == WL_CONNECTED ? "OK" : "SIN CONEXION", wifiReconex,
                mqtt.connected() ? "OK" : "SIN CONEXION", mqttReconex);
  Serial.printf("Publicados: %u (%u bytes) | Recibidos: %u | Rechazados: %u\n", txCount, txBytes, rxCount, cmdRechazados);
#if HAS_SENSORS
  Serial.printf("Buffer: %d/%d (descartadas: %u) | Intervalo: %lus | Umbral gas: %d\n",
                bufCount, BUFFER_MAX, bufDescartadas, intervaloLecturaMs / 1000, gasUmbral);
#endif
#if HAS_ACTUATORS
  Serial.printf("Relé: %s | Buzzer: %s | Servo: %s\n", releOn ? "ON" : "OFF", buzzerOn ? "ON" : "OFF", servoPos.c_str());
#endif
  Serial.println("----------------------------");
}

void leerSerial() {
  static String linea;
  while (Serial.available()) {
    char c = Serial.read();
    if (c != '\n' && c != '\r') { linea += c; continue; }
    linea.trim();
    if (linea.length()) {
      linea.toUpperCase();
      if (linea == "STATUS") imprimirStatus();
      else if (linea == "WIFI OFF") {
        redSimuladaCaida = true;
        if (mqtt.connected()) { mqtt.publish(T_LWT.c_str(), "offline", true); mqtt.disconnect(); }
        WiFi.disconnect(true);
        Serial.println("[PRUEBA] Red desconectada a propósito. Las lecturas se guardan en el buffer.");
      }
      else if (linea == "WIFI ON") {
        redSimuladaCaida = false; wifiBackoff = 2000; mqttBackoff = 1000; lastWifiTry = 0; lastMqttTry = 0;
        WiFi.mode(WIFI_STA); WiFi.begin(WIFI_SSID, WIFI_PASS);
        Serial.println("[PRUEBA] Red habilitada. Reconectando...");
      }
      else if (linea == "AYUDA") Serial.println("RELE ON|OFF, BUZZER ON|OFF, SERVO ABRIR|CERRAR, INTERVALO <5-300>, UMBRAL <500-4000>, STATUS, WIFI OFF|ON");
      else {
        int sp = linea.indexOf(' ');
        String dev = sp > 0 ? linea.substring(0, sp) : linea;
        String val = sp > 0 ? linea.substring(sp + 1) : "";
        if (!procesarComando(dev, val, "serial")) Serial.println("[SERIAL] Instrucción no válida para este nodo. Escribe AYUDA");
      }
    }
    linea = "";
  }
}

// ============================================================
//  setup / loop
// ============================================================
void setup() {
  Serial.begin(115200);
  delay(300);
  setCpuFrequencyMhz(CPU_MHZ);                      // ahorro de energía
  Serial.printf("\n=== AuraHome ESP32 | nodo: %s ===\n", NODE_NAME);

  hexAClave(AES_KEY_HEX, AES_KEY, 16);
  T_TELE   = String(TOPIC_BASE) + "/telemetria";
  T_CMD    = String(TOPIC_BASE) + "/comando";
  T_ESTADO = String(TOPIC_BASE) + "/estado";
  T_LWT    = String(TOPIC_BASE) + "/lwt/" + NODE_NAME;

  prefs.begin("aura", false);
  intervaloLecturaMs = prefs.getULong("interv", INTERVALO_LECTURA_MS);
  gasUmbral          = prefs.getInt("umbral", GAS_UMBRAL_DEF);

  pinMode(PIN_LED_LOCAL, OUTPUT);
#if HAS_SENSORS
  dht.begin();
  analogReadResolution(12);
  analogSetPinAttenuation(PIN_MQ2, ADC_11db);
#endif
#if HAS_ACTUATORS
  pinMode(PIN_RELE, OUTPUT);   digitalWrite(PIN_RELE, RELE_ACTIVO_ALTO ? LOW : HIGH);
  pinMode(PIN_BUZZER, OUTPUT); digitalWrite(PIN_BUZZER, LOW);
  servo.attach(PIN_SERVO);     servo.write(0);
#endif

  // TLS hacia el broker
  if (strlen(BROKER_CA_PEM) > 0) net.setCACert(BROKER_CA_PEM);
  else                           net.setInsecure();         // el payload igual va cifrado con AES-GCM
  mqtt.setServer(BROKER_HOST, BROKER_PORT);
  mqtt.setCallback(alMensaje);
  mqtt.setBufferSize(768);
  mqtt.setKeepAlive(60);                                    // menos tráfico de ping = menos energía
  mqtt.setSocketTimeout(5);

  WiFi.mode(WIFI_STA);
  WiFi.setSleep(true);                                      // modem-sleep: la radio duerme entre balizas
  WiFi.setAutoReconnect(true);
  WiFi.begin(WIFI_SSID, WIFI_PASS);                         // NO se espera: el ESP32 funciona aunque no haya WiFi
  Serial.println("Escribe AYUDA para ver las instrucciones seriales.");
}

void loop() {
  asegurarWifi();
  asegurarMqtt();
  if (mqtt.connected()) mqtt.loop();
  leerSerial();

#if HAS_SENSORS
  if (millis() - lastLectura >= intervaloLecturaMs) { lastLectura = millis(); leerSensores(); }
  drenarBuffer();
  // Contingencia local: el LED de la placa avisa la alarma aunque no haya WiFi ni app
  if (alarmaActiva) {
    if (millis() - lastLedToggle > 250) { lastLedToggle = millis(); digitalWrite(PIN_LED_LOCAL, !digitalRead(PIN_LED_LOCAL)); }
  } else digitalWrite(PIN_LED_LOCAL, LOW);
#endif
  delay(5);       // cede CPU (con modem-sleep reduce consumo)
}
