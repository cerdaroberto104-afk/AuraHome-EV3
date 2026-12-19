package com.aurahome.homesecurity

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Resultado de un intento de inicio de sesión. */
sealed class LoginResult {
    object Ok : LoginResult()
    object OkOffline : LoginResult()          // sin red: validado contra el hash local
    object CredencialesInvalidas : LoginResult()
    object SinRedYSinCredencialLocal : LoginResult()
    data class Error(val mensaje: String) : LoginResult()
}

/** Pequeño cliente HTTPS (solo TLS) con timeouts cortos. */
private object Http {
    data class Resp(val code: Int, val body: String)

    fun request(url: String, method: String, body: String?, bearer: String? = null): Resp {
        require(url.startsWith("https://")) { "Solo se permite HTTPS" }
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 8000
            c.readTimeout = 8000
            c.setRequestProperty("Content-Type", "application/json")
            if (bearer != null) c.setRequestProperty("Authorization", "Bearer $bearer")
            if (body != null) {
                c.doOutput = true
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return Resp(code, text)
        } finally {
            c.disconnect()
        }
    }
}

/**
 * Autenticación con Firebase Auth (REST, correo + contraseña).
 *  - La contraseña viaja por HTTPS y NO se guarda en claro.
 *  - Para poder entrar sin Internet se guarda solo un hash PBKDF2 con sal aleatoria.
 */
object AuthManager {
    private const val PREFS = "aurahome_auth"
    private const val PBKDF2_ITER = 120_000

    private fun p(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun estaLogueado(ctx: Context) = p(ctx).getBoolean("logged", false)
    fun correo(ctx: Context): String = p(ctx).getString("email", "") ?: ""

    fun cerrarSesion(ctx: Context) {
        p(ctx).edit().putBoolean("logged", false).remove("idToken").remove("refreshToken").remove("exp").apply()
    }

    fun login(ctx: Context, email: String, pass: String): LoginResult {
        if (BuildConfig.FIREBASE_API_KEY.isBlank()) return LoginResult.Error("Falta FIREBASE_API_KEY en local.properties")
        return try {
            val body = JSONObject().put("email", email).put("password", pass).put("returnSecureToken", true).toString()
            val r = Http.request(
                "https://identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=${BuildConfig.FIREBASE_API_KEY}",
                "POST", body
            )
            when {
                r.code == 200 -> {
                    val j = JSONObject(r.body)
                    guardarSesion(ctx, email, pass, j.getString("idToken"), j.getString("refreshToken"), j.getString("expiresIn").toLong())
                    LoginResult.Ok
                }
                r.code == 400 || r.code == 401 -> LoginResult.CredencialesInvalidas
                else -> loginOffline(ctx, email, pass)
            }
        } catch (e: IOException) {
            loginOffline(ctx, email, pass)                 // sin red: continuidad operativa
        } catch (e: Exception) {
            LoginResult.Error(e.message ?: "Error inesperado")
        }
    }

    private fun loginOffline(ctx: Context, email: String, pass: String): LoginResult {
        val pr = p(ctx)
        val saltB64 = pr.getString("salt", null)
        val hashB64 = pr.getString("hash", null)
        if (saltB64 == null || hashB64 == null || pr.getString("email", "") != email) return LoginResult.SinRedYSinCredencialLocal
        val calculado = pbkdf2(pass, Base64.decode(saltB64, Base64.NO_WRAP))
        return if (Base64.encodeToString(calculado, Base64.NO_WRAP) == hashB64) {
            pr.edit().putBoolean("logged", true).apply()
            LoginResult.OkOffline
        } else LoginResult.CredencialesInvalidas
    }

    private fun guardarSesion(ctx: Context, email: String, pass: String, idToken: String, refresh: String, expiraEnSeg: Long) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        p(ctx).edit()
            .putBoolean("logged", true)
            .putString("email", email)
            .putString("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString("hash", Base64.encodeToString(pbkdf2(pass, salt), Base64.NO_WRAP))
            .putString("idToken", idToken)
            .putString("refreshToken", refresh)
            .putLong("exp", System.currentTimeMillis() + (expiraEnSeg - 60) * 1000)
            .apply()
    }

    private fun pbkdf2(pass: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(pass.toCharArray(), salt, PBKDF2_ITER, 256)).encoded

    /** Token vigente para consultar Firestore (lo renueva si venció). Null si no se pudo. */
    fun idToken(ctx: Context): String? {
        val pr = p(ctx)
        val token = pr.getString("idToken", null)
        if (token != null && System.currentTimeMillis() < pr.getLong("exp", 0)) return token
        val refresh = pr.getString("refreshToken", null) ?: return null
        return try {
            val r = Http.request(
                "https://securetoken.googleapis.com/v1/token?key=${BuildConfig.FIREBASE_API_KEY}",
                "POST", JSONObject().put("grant_type", "refresh_token").put("refresh_token", refresh).toString()
            )
            if (r.code != 200) return null
            val j = JSONObject(r.body)
            pr.edit().putString("idToken", j.getString("id_token"))
                .putString("refreshToken", j.getString("refresh_token"))
                .putLong("exp", System.currentTimeMillis() + (j.getString("expires_in").toLong() - 60) * 1000).apply()
            j.getString("id_token")
        } catch (e: Exception) {
            null
        }
    }
}

/** Lectura de la base de datos NO estructurada (Firestore) vía REST + HTTPS. */
object FirestoreRepo {
    data class Registro(val ts: Long, val temp: Double, val hum: Double, val gas: Int, val alarma: Boolean, val bufferizado: Boolean)

    /** "Rescata" las últimas N lecturas guardadas por el puente. Lanza IOException si no hay red. */
    fun ultimasTelemetrias(ctx: Context, n: Int): List<Registro> {
        val token = AuthManager.idToken(ctx) ?: throw IOException("Sin token de sesión")
        val query = JSONObject().put(
            "structuredQuery", JSONObject()
                .put("from", JSONArray().put(JSONObject().put("collectionId", "telemetria")))
                .put("orderBy", JSONArray().put(JSONObject().put("field", JSONObject().put("fieldPath", "ts")).put("direction", "DESCENDING")))
                .put("limit", n)
        )
        val url = "https://firestore.googleapis.com/v1/projects/${BuildConfig.FIREBASE_PROJECT_ID}/databases/(default)/documents:runQuery"
        val r = Http.request(url, "POST", query.toString(), token)
        if (r.code != 200) throw IOException("Firestore HTTP ${r.code}")

        val out = ArrayList<Registro>()
        val arr = JSONArray(r.body)
        for (i in 0 until arr.length()) {
            val doc = arr.getJSONObject(i).optJSONObject("document") ?: continue
            val f = doc.getJSONObject("fields")
            out.add(
                Registro(
                    ts = num(f, "ts").toLong(),
                    temp = num(f, "t"),
                    hum = num(f, "h"),
                    gas = num(f, "gas").toInt(),
                    alarma = f.optJSONObject("alarm")?.optBoolean("booleanValue", false) ?: false,
                    bufferizado = f.optJSONObject("buf")?.optBoolean("booleanValue", false) ?: false
                )
            )
        }
        return out
    }

    private fun num(fields: JSONObject, key: String): Double {
        val v = fields.optJSONObject(key) ?: return 0.0
        return when {
            v.has("doubleValue") -> v.getDouble("doubleValue")
            v.has("integerValue") -> v.getString("integerValue").toDouble()
            else -> 0.0
        }
    }
}
