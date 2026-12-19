"""
AuraHome - Puente MQTT -> Firestore (base de datos NO estructurada)
TI3042 Unidad 3 | Roberto Carlos Cerda Flores

Qué hace:
  1. Se suscribe al broker MQTT público (TLS, puerto 8883).
  2. Descifra cada mensaje (AES-128-GCM, el topic va como dato autenticado).
  3. Guarda telemetría, comandos y estado en Firestore.
  4. Si Firestore o Internet fallan, deja los documentos en una cola local
     (cola_pendiente.jsonl) y los reintenta -> no se pierden datos.

Uso:
  pip install -r requirements.txt
  copiar .env.example a .env y completarlo
  python puente_mqtt_firestore.py
"""
import base64
import json
import os
import sys
import threading
import time
from datetime import datetime, timezone

import paho.mqtt.client as mqtt
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from dotenv import load_dotenv

import firebase_admin
from firebase_admin import credentials, firestore

load_dotenv()

BROKER_HOST = os.getenv("MQTT_HOST", "broker.hivemq.com")
BROKER_PORT = int(os.getenv("MQTT_PORT", "8883"))
TOPIC_BASE = os.getenv("TOPIC_BASE", "")
AES_KEY_HEX = os.getenv("AES_KEY_HEX", "")
SERVICE_ACCOUNT = os.getenv("FIREBASE_SERVICE_ACCOUNT", "serviceAccountKey.json")
COLA_ARCHIVO = os.path.join(os.path.dirname(os.path.abspath(__file__)), "cola_pendiente.jsonl")

if not TOPIC_BASE or len(AES_KEY_HEX) != 32:
    sys.exit("Falta TOPIC_BASE o AES_KEY_HEX (32 hex) en .env")

AES = AESGCM(bytes.fromhex(AES_KEY_HEX))
T_TELE = f"{TOPIC_BASE}/telemetria"
T_CMD = f"{TOPIC_BASE}/comando"
T_ESTADO = f"{TOPIC_BASE}/estado"
T_LWT = f"{TOPIC_BASE}/lwt/+"

cred = credentials.Certificate(SERVICE_ACCOUNT)
firebase_admin.initialize_app(cred)
db = firestore.client()

lock = threading.Lock()


# ----------------------------------------------------------------- cifrado
def descifrar(b64: bytes, topic: str):
    """Formato: Base64( IV[12] | CIFRADO | TAG[16] ). Devuelve dict o None si no autentica."""
    try:
        raw = base64.b64decode(b64, validate=True)
        if len(raw) < 12 + 16:
            return None
        iv, ct_tag = raw[:12], raw[12:]
        plano = AES.decrypt(iv, ct_tag, topic.encode("utf-8"))
        return json.loads(plano.decode("utf-8"))
    except Exception as e:  # InvalidTag, base64, JSON...
        print(f"[SEG] Mensaje descartado en {topic}: {type(e).__name__}")
        return None


# ----------------------------------------------------- escritura a Firestore
def escribir(operacion: dict) -> bool:
    """operacion = {'col': str, 'doc': str|None, 'data': dict, 'merge': bool}"""
    try:
        col = db.collection(operacion["col"])
        ref = col.document(operacion["doc"]) if operacion.get("doc") else col.document()
        ref.set(operacion["data"], merge=operacion.get("merge", False))
        return True
    except Exception as e:
        print(f"[FIRESTORE] Error: {type(e).__name__}: {e}")
        return False


def encolar(operacion: dict):
    with lock:
        with open(COLA_ARCHIVO, "a", encoding="utf-8") as f:
            f.write(json.dumps(operacion, ensure_ascii=False) + "\n")
    print("[COLA] Sin conexión a Firestore: operación guardada localmente")


def guardar(operacion: dict):
    if not escribir(operacion):
        encolar(operacion)


def reintentar_cola():
    """Hilo que cada 20 s intenta enviar lo que quedó pendiente (continuidad operativa)."""
    while True:
        time.sleep(20)
        with lock:
            if not os.path.exists(COLA_ARCHIVO):
                continue
            with open(COLA_ARCHIVO, "r", encoding="utf-8") as f:
                lineas = [l for l in f.read().splitlines() if l.strip()]
        if not lineas:
            continue
        restantes = []
        enviadas = 0
        for i, l in enumerate(lineas):
            op = json.loads(l)
            if escribir(op):
                enviadas += 1
            else:
                restantes = lineas[i:]
                break
        with lock:
            if restantes:
                with open(COLA_ARCHIVO, "w", encoding="utf-8") as f:
                    f.write("\n".join(restantes) + "\n")
            else:
                os.remove(COLA_ARCHIVO)
        if enviadas:
            print(f"[COLA] Sincronizadas {enviadas} operaciones pendientes")


# ------------------------------------------------------------------- MQTT
def ahora_iso():
    return datetime.now(timezone.utc).isoformat(timespec="seconds")


def on_connect(client, userdata, flags, reason_code, properties):
    if reason_code.is_failure:
        print(f"[MQTT] Conexión rechazada: {reason_code}")
        return
    print(f"[MQTT] Conectado a {BROKER_HOST}:{BROKER_PORT} (TLS)")
    client.subscribe([(T_TELE, 1), (T_CMD, 1), (T_ESTADO, 1), (T_LWT, 1)])


def on_disconnect(client, userdata, flags, reason_code, properties):
    print(f"[MQTT] Desconectado ({reason_code}). paho reintentará solo con espera exponencial")


def on_message(client, userdata, msg):
    topic = msg.topic

    # Last Will / presencia (texto plano, no contiene datos personales)
    if topic.startswith(f"{TOPIC_BASE}/lwt/"):
        nodo = topic.rsplit("/", 1)[-1]
        estado = msg.payload.decode("utf-8", "ignore")
        print(f"[LWT] nodo {nodo}: {estado}")
        guardar({"col": "nodos", "doc": nodo,
                 "data": {"estado": estado, "actualizado": ahora_iso()}, "merge": True})
        return

    datos = descifrar(msg.payload, topic)
    if datos is None:
        return

    if topic == T_TELE:
        ts = int(datos.get("ts") or 0) or int(time.time())
        doc_id = f"{ts}-{datos.get('seq', 0)}"          # idempotente: evita duplicados por retained
        datos["ts"] = ts
        datos["fecha"] = datetime.fromtimestamp(ts, timezone.utc).isoformat(timespec="seconds")
        datos["recibido"] = ahora_iso()
        print(f"[TELE] {datos}")
        guardar({"col": "telemetria", "doc": doc_id, "data": datos})
        guardar({"col": "estado", "doc": "ultima_telemetria", "data": datos, "merge": False})

    elif topic == T_CMD:
        datos["recibido"] = ahora_iso()
        print(f"[CMD ] {datos}")
        guardar({"col": "comandos", "doc": f"{datos.get('ts', 0)}-{datos.get('id', '')}", "data": datos})

    elif topic == T_ESTADO:
        datos["recibido"] = ahora_iso()
        print(f"[ESTADO] {datos}")
        guardar({"col": "estado", "doc": "actuadores", "data": datos, "merge": False})


def main():
    threading.Thread(target=reintentar_cola, daemon=True).start()
    c = mqtt.Client(mqtt.CallbackAPIVersion.VERSION2, client_id=f"aurahome-puente-{os.getpid()}")
    c.tls_set()  # valida el certificado del broker con las CA del sistema
    c.on_connect = on_connect
    c.on_disconnect = on_disconnect
    c.on_message = on_message
    c.reconnect_delay_set(min_delay=1, max_delay=30)
    print(f"[PUENTE] Escuchando {TOPIC_BASE}/# ...")
    c.connect_async(BROKER_HOST, BROKER_PORT, keepalive=60)
    c.loop_forever(retry_first_connection=True)


if __name__ == "__main__":
    main()
