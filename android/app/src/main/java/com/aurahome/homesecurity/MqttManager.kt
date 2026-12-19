package com.aurahome.homesecurity

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.hivemq.client.mqtt.MqttClient
import com.hivemq.client.mqtt.MqttClientState
import com.hivemq.client.mqtt.MqttGlobalPublishFilter
import com.hivemq.client.mqtt.datatypes.MqttQos
import com.hivemq.client.mqtt.mqtt3.Mqtt3AsyncClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.TimeUnit

/**
 * Comunicación inalámbrica App <-> ESP32 mediante MQTT sobre TLS (puerto 8883).
 *  - Todo payload va cifrado con AES-128-GCM (CryptoManager).
 *  - Reconexión automática con espera exponencial (1 s ... 30 s).
 *  - Comandos sin conexión -> cola local (LocalStore) -> se envían al reconectar.
 *  - Ahorro de energía: la conexión solo existe mientras hay una pantalla visible
 *    (acquire/release); keep-alive de 60 s; sin polling.
 */
object MqttManager {

    data class Telemetria(
        val temp: Double, val hum: Double, val gas: Int,
        val alarma: Boolean, val ts: Long, val bufferizada: Boolean
    )

    enum class ResultadoEnvio { ENVIADO, EN_COLA }

    interface Listener {
        fun onConexion(conectado: Boolean) {}
        fun onTelemetria(t: Telemetria) {}
        fun onEstado(estado: JSONObject) {}
        fun onNodo(nodo: String, enLinea: Boolean) {}
        fun onPendientes(cantidad: Int) {}
    }

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<Listener>()
    private var appCtx: Context? = null
    private var client: Mqtt3AsyncClient? = null
    private var scope: CoroutineScope? = null
    private var loop: Job? = null
    private var usuarios = 0

    @Volatile var conectado = false
        private set

    // ------------------------------------------------------------------ ciclo de vida
    @Synchronized
    fun acquire(ctx: Context, l: Listener) {
        appCtx = ctx.applicationContext
        listeners.add(l)
        usuarios++
        if (usuarios == 1) iniciar()
        else {
            l.onConexion(conectado)
            l.onPendientes(LocalStore.cantidadPendientes(ctx))
        }
    }

    @Synchronized
    fun release(l: Listener) {
        if (!listeners.remove(l)) return           // este listener nunca se registró
        usuarios = (usuarios - 1).coerceAtLeast(0)
        if (usuarios == 0) detener()
    }

    private fun iniciar() {
        val ctx = appCtx ?: return
        if (!Config.configuracionValida()) {
            notificarConexion(false)
            return
        }
        val c = MqttClient.builder()
            .useMqttVersion3()
            .identifier("aurahome-app-" + UUID.randomUUID().toString().take(8))
            .serverHost(Config.MQTT_HOST)
            .serverPort(Config.MQTT_PORT)
            .sslWithDefaultConfig()                       // TLS validando el certificado del broker
            .addDisconnectedListener { notificarConexion(false) }
            .buildAsync()
        client = c

        // Un único receptor global de mensajes (no se duplica al reconectar)
        c.publishes(MqttGlobalPublishFilter.ALL) { p ->
            val topic = p.topic.toString()
            val payload = String(p.payloadAsBytes, Charsets.UTF_8)
            procesarMensaje(topic, payload)
        }

        val s = CoroutineScope(Dispatchers.IO + SupervisorJob())
        scope = s
        loop = s.launch {
            var espera = 1_000L
            while (isActive) {
                if (c.state == MqttClientState.DISCONNECTED) {
                    try {
                        conectarYSuscribir(c)
                        espera = 1_000L
                        vaciarCola(ctx, c)
                    } catch (e: Exception) {
                        notificarConexion(false)
                        espera = (espera * 2).coerceAtMost(30_000L)      // 1,2,4,8,16,30,30...
                    }
                }
                delay(if (c.state.isConnected) 5_000L else espera)
            }
        }
    }

    private fun detener() {
        loop?.cancel()
        scope?.cancel()
        try { client?.disconnect() } catch (e: Exception) { }
        client = null
        conectado = false
    }

    private fun conectarYSuscribir(c: Mqtt3AsyncClient) {
        c.connectWith().keepAlive(60).cleanSession(true).send().get(10, TimeUnit.SECONDS)
        c.subscribeWith().topicFilter(Config.TOPIC_TELEMETRIA).qos(MqttQos.AT_MOST_ONCE).send().get(10, TimeUnit.SECONDS)
        c.subscribeWith().topicFilter(Config.TOPIC_ESTADO).qos(MqttQos.AT_LEAST_ONCE).send().get(10, TimeUnit.SECONDS)
        c.subscribeWith().topicFilter(Config.TOPIC_LWT_ALL).qos(MqttQos.AT_LEAST_ONCE).send().get(10, TimeUnit.SECONDS)
        notificarConexion(true)
    }

    // ------------------------------------------------------------------ recepción
    private fun procesarMensaje(topic: String, payload: String) {
        if (topic.startsWith(Config.TOPIC_LWT_PREFIX)) {
            val nodo = topic.removePrefix(Config.TOPIC_LWT_PREFIX)
            val enLinea = payload == "online"
            main.post { listeners.forEach { it.onNodo(nodo, enLinea) } }
            return
        }
        val plano = CryptoManager.descifrar(payload, topic) ?: return    // alterado / otra clave -> se ignora
        val j = try { JSONObject(plano) } catch (e: Exception) { return }

        when (topic) {
            Config.TOPIC_TELEMETRIA -> {
                val t = Telemetria(
                    temp = j.optDouble("t", 0.0), hum = j.optDouble("h", 0.0),
                    gas = j.optInt("gas", 0), alarma = j.optBoolean("alarm", false),
                    ts = j.optLong("ts", 0), bufferizada = j.optBoolean("buf", false)
                )
                appCtx?.let { LocalStore.guardarUltimaTelemetria(it, j) }     // respaldo local
                main.post { listeners.forEach { it.onTelemetria(t) } }
            }
            Config.TOPIC_ESTADO -> main.post { listeners.forEach { it.onEstado(j) } }
        }
    }

    // ------------------------------------------------------------------ envío
    /** Envía un comando; si no hay conexión lo guarda en la cola local. */
    fun enviarComando(ctx: Context, dispositivo: String, valor: String): ResultadoEnvio {
        val cmd = JSONObject()
            .put("d", dispositivo).put("v", valor)
            .put("ts", System.currentTimeMillis() / 1000)
            .put("id", UUID.randomUUID().toString().take(8))
        val c = client
        if (conectado && c != null) {
            try {
                publicar(c, cmd)
                return ResultadoEnvio.ENVIADO
            } catch (e: Exception) {
                // cae a la cola
            }
        }
        LocalStore.encolar(ctx, cmd)
        notificarPendientes(ctx)
        return ResultadoEnvio.EN_COLA
    }

    private fun publicar(c: Mqtt3AsyncClient, cmd: JSONObject) {
        val b64 = CryptoManager.cifrar(cmd.toString(), Config.TOPIC_COMANDO)
        c.publishWith().topic(Config.TOPIC_COMANDO).payload(b64.toByteArray(Charsets.UTF_8))
            .qos(MqttQos.AT_LEAST_ONCE).retain(false).send().get(5, TimeUnit.SECONDS)
    }

    /** Sincroniza la cola local cuando vuelve la conexión. Descarta comandos vencidos (TTL). */
    private fun vaciarCola(ctx: Context, c: Mqtt3AsyncClient) {
        val ahora = System.currentTimeMillis() / 1000
        for (cmd in LocalStore.pendientes(ctx)) {
            val id = cmd.optString("id")
            if (ahora - cmd.optLong("ts", 0) > Config.COMANDO_TTL_SEG) {
                LocalStore.quitar(ctx, id)                          // demasiado viejo: no se ejecuta
                continue
            }
            try {
                cmd.put("ts", ahora)                                // se re-sella para pasar la ventana anti-replay del ESP32
                publicar(c, cmd)
                LocalStore.quitar(ctx, id)
            } catch (e: Exception) {
                break                                               // se reintentará en la próxima conexión
            }
        }
        notificarPendientes(ctx)
    }

    // ------------------------------------------------------------------ notificaciones a la UI
    private fun notificarConexion(ok: Boolean) {
        conectado = ok
        main.post { listeners.forEach { it.onConexion(ok) } }
        appCtx?.let { notificarPendientes(it) }
    }

    private fun notificarPendientes(ctx: Context) {
        val n = LocalStore.cantidadPendientes(ctx)
        main.post { listeners.forEach { it.onPendientes(n) } }
    }
}
