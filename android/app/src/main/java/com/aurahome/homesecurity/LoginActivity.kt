package com.aurahome.homesecurity

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Inicio de sesión con Firebase Auth (HTTPS).
 * Control de acceso (ISO 27001 A.9): sin sesión no se abre ni el Dashboard ni el Control.
 */
class LoginActivity : AppCompatActivity() {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (AuthManager.estaLogueado(this)) {
            irAlDashboard()
            return
        }
        setContentView(R.layout.activity_login)

        val etUsuario = findViewById<TextInputEditText>(R.id.etUsuario)
        val etPassword = findViewById<TextInputEditText>(R.id.etPassword)
        val btnLogin = findViewById<MaterialButton>(R.id.btnLogin)
        val tvError = findViewById<TextView>(R.id.tvError)

        etUsuario.setText(AuthManager.correo(this))

        btnLogin.setOnClickListener {
            val correo = etUsuario.text.toString().trim()
            val clave = etPassword.text.toString()

            if (correo.isEmpty() || clave.isEmpty()) {
                mostrarError(tvError, "⚠️ Completa todos los campos")
                return@setOnClickListener
            }

            btnLogin.isEnabled = false
            btnLogin.text = "Verificando..."
            tvError.visibility = View.GONE

            scope.launch {
                val resultado = withContext(Dispatchers.IO) { AuthManager.login(this@LoginActivity, correo, clave) }
                btnLogin.isEnabled = true
                btnLogin.text = "INGRESAR"

                when (resultado) {
                    is LoginResult.Ok -> irAlDashboard()
                    is LoginResult.OkOffline -> irAlDashboard()
                    is LoginResult.CredencialesInvalidas -> mostrarError(tvError, "❌ Correo o contraseña incorrectos")
                    is LoginResult.SinRedYSinCredencialLocal ->
                        mostrarError(tvError, "📡 Sin Internet. El primer inicio de sesión requiere conexión.")
                    is LoginResult.Error -> mostrarError(tvError, "⚠️ ${resultado.mensaje}")
                }
            }
        }
    }

    private fun mostrarError(tv: TextView, msg: String) {
        tv.text = msg
        tv.visibility = View.VISIBLE
    }

    private fun irAlDashboard() {
        startActivity(Intent(this, DashboardActivity::class.java))
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }
}
