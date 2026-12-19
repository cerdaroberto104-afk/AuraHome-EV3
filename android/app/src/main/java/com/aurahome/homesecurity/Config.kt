package com.aurahome.homesecurity

/** Configuración tomada de BuildConfig (que a su vez lee local.properties). */
object Config {
    val MQTT_HOST: String get() = BuildConfig.MQTT_HOST
    val MQTT_PORT: Int get() = BuildConfig.MQTT_PORT
    val TOPIC_BASE: String get() = BuildConfig.TOPIC_BASE

    val TOPIC_TELEMETRIA: String get() = "${BuildConfig.TOPIC_BASE}/telemetria"
    val TOPIC_COMANDO: String get() = "${BuildConfig.TOPIC_BASE}/comando"
    val TOPIC_ESTADO: String get() = "${BuildConfig.TOPIC_BASE}/estado"
    val TOPIC_LWT_PREFIX: String get() = "${BuildConfig.TOPIC_BASE}/lwt/"
    val TOPIC_LWT_ALL: String get() = "${BuildConfig.TOPIC_BASE}/lwt/+"

    /** Un comando guardado sin conexión más viejo que esto NO se envía (seguridad: no abrir una puerta "tarde"). */
    const val COMANDO_TTL_SEG = 10 * 60L

    fun configuracionValida(): Boolean =
        BuildConfig.TOPIC_BASE.isNotBlank() && BuildConfig.AES_KEY_HEX.length == 32
}
