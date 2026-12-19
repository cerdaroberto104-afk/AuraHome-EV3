// ============================================================
//  AuraHome - config.h  (opciones NO secretas)
//  TI3042 Unidad 3 - Roberto Cerda
// ============================================================
#pragma once

// ---------- ROL DEL NODO --------------------------------------------------
//  EV3 (todo simulado en Wokwi): un solo ESP32 con sensores + actuadores -> 1 y 1
//  (Para una entrega con hardware real, separa roles: físico HAS_SENSORS 1 / HAS_ACTUATORS 0)
#define HAS_SENSORS    1
#define HAS_ACTUATORS  1

#if HAS_SENSORS && !HAS_ACTUATORS
  #define NODE_NAME "sensores"
#elif HAS_ACTUATORS && !HAS_SENSORS
  #define NODE_NAME "actuadores"
#else
  #define NODE_NAME "completo"          // un solo ESP32 con todo conectado
#endif

// ---------- PINES ---------------------------------------------------------
#define PIN_DHT        4      // DHT22 (DATA)
#define PIN_MQ2        34     // Sensor de gas MQ-2 (Wokwi: wokwi-gas-sensor, salida AOUT)
#define PIN_RELE       26     // Relé / luz (en Wokwi: LED amarillo)
#define PIN_BUZZER     25     // Buzzer
#define PIN_SERVO      18     // Servo de la cerradura
#define PIN_LED_LOCAL  2      // LED azul de la placa: indicador local de alarma
#define RELE_ACTIVO_ALTO 1    // 1 = HIGH enciende; 0 si tu módulo relé es activo en LOW

// ---------- UMBRALES Y TIEMPOS (optimización de energía) ------------------
#define GAS_UMBRAL_DEF       2000      // 0-4095 (ADC 12 bits). Ajustable por comando UMBRAL
#define MQ2_CALENTAMIENTO_MS 5000UL    // el MQ-2 real necesita ~20 s; en simulación bastan 5 s
#define INTERVALO_LECTURA_MS 10000UL   // cada cuánto se LEE (ajustable por comando INTERVALO)
#define HEARTBEAT_MS         60000UL   // si nada cambia, igual se publica cada 60 s
#define DELTA_TEMP           0.3f      // °C  - cambio mínimo para publicar
#define DELTA_HUM            2.0f      // %HR
#define DELTA_GAS            80        // cuentas ADC
#define CPU_MHZ              80        // 80 MHz en vez de 240 -> menos consumo

// ---------- ALMACENAMIENTO TEMPORAL EN EL MICROCONTROLADOR ----------------
#define BUFFER_MAX           120       // lecturas que se guardan si no hay conexión

// ---------- SEGURIDAD -----------------------------------------------------
#define CMD_VENTANA_SEG      120       // un comando con más de 120 s de antigüedad se rechaza (anti-replay)
