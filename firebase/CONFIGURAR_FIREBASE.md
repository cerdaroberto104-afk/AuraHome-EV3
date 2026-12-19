# Configurar Firebase (gratis, plan Spark)

1. https://console.firebase.google.com → **Agregar proyecto** (p. ej. `aurahome-rcerda`). Desactiva Analytics.
2. **Build → Firestore Database → Crear base de datos** → ubicación `southamerica-east1` (o la más cercana) → **modo producción**.
3. Pestaña **Reglas** → pega `firestore.rules` → **Publicar**.
4. **Build → Authentication → Comenzar → Correo/contraseña → Habilitar**. En la pestaña *Usuarios* → **Agregar usuario** (tu correo + contraseña). Este es el login de la app.
5. **Configuración del proyecto (⚙) → General**:
   * *ID del proyecto* → `FIREBASE_PROJECT_ID` (local.properties)
   * *Clave de API web* → `FIREBASE_API_KEY` (local.properties). Si no aparece, registra una "app web" `</>` y vuelve a mirar.
6. **Configuración del proyecto → Cuentas de servicio → Generar nueva clave privada** → guarda el JSON como `puente/serviceAccountKey.json` (NO lo subas a GitHub).

Colecciones que crea el puente automáticamente: `telemetria`, `comandos`, `estado`, `nodos`.

Por qué es seguro: las reglas solo permiten **leer** a usuarios autenticados; escribir solo puede el puente (SDK Admin con clave de servicio). La clave de API web no es un secreto (identifica el proyecto), lo protege Auth + reglas.
