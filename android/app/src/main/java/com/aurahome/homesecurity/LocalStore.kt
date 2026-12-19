package com.aurahome.homesecurity

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Almacenamiento temporal en el dispositivo móvil.
 *  - Cola de comandos pendientes (cuando no hay conexión). Se envían al reconectar.
 *  - Última telemetría conocida (para mostrar datos aunque no haya red).
 */
object LocalStore {
    private const val PREFS = "aurahome_store"
    private const val K_PENDING = "pending"
    private const val K_LAST_TELE = "last_tele"

    private fun p(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun pendientes(ctx: Context): List<JSONObject> {
        val arr = try { JSONArray(p(ctx).getString(K_PENDING, "[]")) } catch (e: Exception) { JSONArray() }
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    @Synchronized
    fun encolar(ctx: Context, cmd: JSONObject) {
        val arr = JSONArray()
        pendientes(ctx).takeLast(49).forEach { arr.put(it) }      // máximo 50 comandos guardados
        arr.put(cmd)
        p(ctx).edit().putString(K_PENDING, arr.toString()).apply()
    }

    @Synchronized
    fun quitar(ctx: Context, id: String) {
        val arr = JSONArray()
        pendientes(ctx).filter { it.optString("id") != id }.forEach { arr.put(it) }
        p(ctx).edit().putString(K_PENDING, arr.toString()).apply()
    }

    fun cantidadPendientes(ctx: Context): Int = pendientes(ctx).size

    fun guardarUltimaTelemetria(ctx: Context, json: JSONObject) {
        p(ctx).edit().putString(K_LAST_TELE, json.toString()).apply()
    }

    fun ultimaTelemetria(ctx: Context): JSONObject? =
        try { p(ctx).getString(K_LAST_TELE, null)?.let { JSONObject(it) } } catch (e: Exception) { null }
}
