package com.aurahome.homesecurity

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Monitoreo en tiempo real (MQTT cifrado) + historial rescatado desde Firestore.
 * Sin conexión muestra la última lectura guardada localmente.
 */
class DashboardActivity : AppCompatActivity() {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val fmt = SimpleDateFormat("dd/MM HH:mm:ss", Locale.getDefault())

    private lateinit var tvEstado: TextView
    private lateinit var tvActualizacion: TextView
    private lateinit var tvConexion: TextView
    private lateinit var tvNodos: TextView
    private lateinit var tvPendientes: TextView
    private lateinit var tvTemp: TextView
    private lateinit var tvHum: TextView
    private lateinit var tvGas: TextView
    private lateinit var tvAlarma: TextView
    private lateinit var tvHistorial: TextView

    private var nodoSensores = false
    private var nodoActuadores = false

    private val listener = object : MqttManager.Listener {
        override fun onConexion(conectado: Boolean) {
            tvConexion.text = if (conectado) "🟢 Broker MQTT conectado · 🔒 TLS + AES-128-GCM"
            else "🔴 Sin conexión · reintentando automáticamente…"
            tvConexion.setTextColor(Color.parseColor(if (conectado) "#3FB950" else "#F85149"))
            if (conectado) cargarHistorial()          // al reconectar se rescatan los mensajes guardados
        }

        override fun onTelemetria(t: MqttManager.Telemetria) = mostrar(t.temp, t.hum, t.gas, t.alarma, t.ts, t.bufferizada, false)

        override fun onNodo(nodo: String, enLinea: Boolean) {
            if (nodo == "sensores") nodoSensores = enLinea
            if (nodo == "actuadores") nodoActuadores = enLinea
            if (nodo == "completo") { nodoSensores = enLinea; nodoActuadores = enLinea }
            tvNodos.text = "ESP32 sensores: ${if (nodoSensores) "🟢 en línea" else "⚪ offline"}   ·   actuadores: ${if (nodoActuadores) "🟢 en línea" else "⚪ offline"}"
        }

        override fun onPendientes(cantidad: Int) {
            tvPendientes.text = if (cantidad > 0) "📥 $cantidad comando(s) en cola local, se enviarán al reconectar" else "📥 Cola local vacía"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Control de acceso (ISO 27001 A.9)
        if (!AuthManager.estaLogueado(this)) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }
        setContentView(R.layout.activity_dashboard)

        tvEstado = findViewById(R.id.tvEstado)
        tvActualizacion = findViewById(R.id.tvUltimaActualizacion)
        tvConexion = findViewById(R.id.tvConexion)
        tvNodos = findViewById(R.id.tvNodos)
        tvPendientes = findViewById(R.id.tvPendientes)
        tvTemp = findViewById(R.id.tvTemperatura)
        tvHum = findViewById(R.id.tvHumedad)
        tvGas = findViewById(R.id.tvGas)
        tvAlarma = findViewById(R.id.tvAlarma)
        tvHistorial = findViewById(R.id.tvHistorial)

        findViewById<MaterialButton>(R.id.btnControl).setOnClickListener {
            startActivity(Intent(this, ControlActivity::class.java))
        }
        findViewById<MaterialButton>(R.id.btnActualizar).setOnClickListener { cargarHistorial() }
        findViewById<MaterialButton>(R.id.btnLogout).setOnClickListener {
            AuthManager.cerrarSesion(this)
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
        }

        // Mientras no llegue nada en vivo, se muestra lo último guardado en el teléfono
        LocalStore.ultimaTelemetria(this)?.let { j ->
            mostrar(j.optDouble("t"), j.optDouble("h"), j.optInt("gas"), j.optBoolean("alarm"), j.optLong("ts"), false, true)
        }
    }

    override fun onStart() {
        super.onStart()
        if (AuthManager.estaLogueado(this)) MqttManager.acquire(this, listener)
    }

    override fun onStop() {
        super.onStop()
        MqttManager.release(listener)          // ahorro de batería: se cierra la conexión al salir de pantalla
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    private fun mostrar(temp: Double, hum: Double, gas: Int, alarma: Boolean, ts: Long, bufferizada: Boolean, desdeCache: Boolean) {
        tvTemp.text = String.format(Locale.US, "%.1f°C", temp)
        tvHum.text = String.format(Locale.US, "%.0f%%", hum)
        tvGas.text = if (alarma) "¡ALERTA! ($gas)" else "Normal ($gas)"
        tvGas.setTextColor(Color.parseColor(if (alarma) "#F85149" else "#3FB950"))
        tvAlarma.text = if (alarma) "ACTIVA" else "OK"
        tvAlarma.setTextColor(Color.parseColor(if (alarma) "#F85149" else "#3FB950"))
        tvEstado.text = if (alarma) "🚨 ALERTA DE GAS/HUMO" else "✅ Sistema Activo"
        tvEstado.setTextColor(Color.parseColor(if (alarma) "#F85149" else "#3FB950"))
        val cuando = if (ts > 0) fmt.format(Date(ts * 1000)) else "--"
        tvActualizacion.text = when {
            desdeCache -> "Último dato guardado en el teléfono: $cuando"
            bufferizada -> "Lectura recuperada del buffer del ESP32: $cuando"
            else -> "Última actualización: $cuando"
        }
    }

    /** Rescata los últimos mensajes desde la base de datos no estructurada (Firestore). */
    private fun cargarHistorial() {
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { FirestoreRepo.ultimasTelemetrias(this@DashboardActivity, 6) }
            }
            r.onSuccess { lista ->
                tvHistorial.text = if (lista.isEmpty()) "Sin registros en Firestore todavía"
                else lista.joinToString("\n") {
                    "${fmt.format(Date(it.ts * 1000))}  ${"%.1f".format(Locale.US, it.temp)}°C  ${"%.0f".format(Locale.US, it.hum)}%  gas ${it.gas}" +
                        (if (it.alarma) " 🚨" else "") + (if (it.bufferizado) " ⏪" else "")
                }
            }
            r.onFailure { tvHistorial.text = "☁️ Firestore no disponible (${it.message}). Se muestran datos locales." }
        }
    }
}
