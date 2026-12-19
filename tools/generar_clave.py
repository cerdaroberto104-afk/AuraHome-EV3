"""Genera la clave AES-128 y un prefijo de topic único para AuraHome."""
import secrets
print("AES_KEY_HEX =", secrets.token_hex(16))
print("TOPIC_BASE  = aurahome/rcerda-" + secrets.token_hex(4))
print("\nPega los MISMOS valores en: esp32/aurahome_esp32/secrets.h, puente/.env y android/local.properties")
