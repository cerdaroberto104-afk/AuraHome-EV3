package com.aurahome.homesecurity

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.widget.ImageButton
import android.widget.Switch
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import org.json.JSONObject

/**
 * Envío de instrucciones a los actuadores del ESP32 (relé, buzzer, servo) y al nodo de sensores
 * (intervalo de lectura) por MQTT cifrado. Sin conexión, las instrucciones quedan en cola local.
 */
class ControlActivity : AppCompatActivity() {

    private lateinit var tvConexion: TextView
    private lateinit var tvEstado: TextView
    private lateinit var tvUltimo: TextView
    private lateinit var swRele: Switch
    private lateinit var swBuzzer: Switch
    private var actualizandoUi = false

    private val listener = object : MqttManager.Listener {
        override fun onConexion(conectado: Boolean) {
            tvConexion.text = if (conectado) "🟢 Conectado" else "🔴 Sin conexión"
            tvConexion.setTextColor(Color.parseColor(if (conectado) "#3FB950" else "#F85149"))
        }

        override fun onEstado(estado: JSONObject) {
            // Confirmación real que envía el ESP32 (no es un "OK" supuesto)
            tvUltimo.text = "📡 ESP32 confirmó: ${estado.optString("ult", "-")} (origen: ${estado.optString("org", "-")}) · " +
                "servo ${estado.optString("servo", "-")}"
            actualizandoUi = true
            swRele.isChecked = estado.optBoolean("rele", swRele.isChecked)
            swBuzzer.isChecked = estado.optBoolean("buzzer", swBuzzer.isChecked)
            actualizandoUi = false
        }

        override fun onPendientes(cantidad: Int) {
            if (cantidad > 0) tvEstado.text = "📥 $cantidad instrucción(es) en cola local · se enviarán al reconectar"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (!AuthManager.estaLogueado(this)) {          // Control de acceso
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }
        setContentView(R.layout.activity_control)

        tvConexion = findViewById(R.id.tvConexionControl)
        tvEstado = findViewById(R.id.tvEstadoControl)
        tvUltimo = findViewById(R.id.tvUltimoComando)
        swRele = findViewById(R.id.switchRele)
        swBuzzer = findViewById(R.id.switchBuzzer)

        findViewById<ImageButton>(R.id.btnAtrasControl).setOnClickListener { finish() }

        swRele.setOnCheckedChangeListener { _, on -> if (!actualizandoUi) enviar("RELE", if (on) "ON" else "OFF") }
        swBuzzer.setOnCheckedChangeListener { _, on -> if (!actualizandoUi) enviar("BUZZER", if (on) "ON" else "OFF") }
        findViewById<MaterialButton>(R.id.btnServoAbrir).setOnClickListener { enviar("SERVO", "ABRIR") }
        findViewById<MaterialButton>(R.id.btnServoCerrar).setOnClickListener { enviar("SERVO", "CERRAR") }

        // Optimización de energía: el usuario decide cada cuánto lee el sensor
        findViewById<MaterialButton>(R.id.btnInt5).setOnClickListener { enviar("INTERVALO", "5") }
        findViewById<MaterialButton>(R.id.btnInt15).setOnClickListener { enviar("INTERVALO", "15") }
        findViewById<MaterialButton>(R.id.btnInt60).setOnClickListener { enviar("INTERVALO", "60") }
    }

    override fun onStart() {
        super.onStart()
        if (AuthManager.estaLogueado(this)) MqttManager.acquire(this, listener)
    }

    override fun onStop() {
        super.onStop()
        MqttManager.release(listener)
    }

    private fun enviar(dispositivo: String, valor: String) {
        val r = MqttManager.enviarComando(this, dispositivo, valor)
        tvEstado.text = when (r) {
            MqttManager.ResultadoEnvio.ENVIADO -> "✅ Enviado cifrado: $dispositivo $valor (esperando confirmación del ESP32…)"
            MqttManager.ResultadoEnvio.EN_COLA -> "📥 Sin conexión: $dispositivo $valor guardado en cola local"
        }
    }
}
