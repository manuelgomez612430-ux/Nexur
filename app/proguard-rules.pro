# --- REGLAS BASE ---
-optimizationpasses 5
-allowaccessmodification
-keepattributes Signature,Annotation*,EnclosingMethod,InnerClasses
-dontwarn javax.annotation.**

# --- ENTIDADES Y MODELOS (CRÍTICO) ---
# Room y Firestore instancian estas clases por reflexión, por lo que deben sobrevivir.
# Este es el ÚNICO -keep masivo que hace falta: el resto de librerías
# (Room, Gson, Retrofit, OkHttp, Glide, Ktor, Supabase, Firebase) ya incluyen
# sus propias "consumer rules", y mantenerlas todas anulaba R8 por completo
# (el dex pasaba de ~5 MB a ~15 MB).
-keep class com.gomezmart.app.data.** { *; }
-keep class com.gomezmart.app.data.**$* { *; }

# --- FIREBASE ---
# Firebase Auth / Firestore / Messaging ya traen consumer rules.
# Solo se conserva lo que la app usa por reflexión (modelos de chat, etc.).
-keep interface com.gomezmart.app.network.PeruConsultasApi { *; }
-keep interface com.gomezmart.app.network.PeruConsultasApiInternal { *; }
-keep class com.gomezmart.app.network.DniResponse { *; }
-keep class com.gomezmart.app.network.DniData { *; }
-keep class com.gomezmart.app.network.RucResponse { *; }
-keep class com.gomezmart.app.network.RucData { *; }
-keep class com.gomezmart.app.network.BootReceiver { *; }
-keep class com.gomezmart.app.network.MyFirebaseMessagingService { *; }
-keep class com.gomezmart.app.network.ChatBackupWorker { *; }
-keep class com.gomezmart.app.network.ChatOutboxWorker { *; }
-keep class com.gomezmart.app.network.ChatRelayPullWorker { *; }
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
-dontwarn com.google.firebase.**
-dontwarn com.google.android.gms.**



# --- ROOM ---
-dontwarn androidx.room.**

# --- RETROFIT / GSON ---
# Gson usa reflexión para el mapeo de modelos: se conservan los DTOs del paquete data.
-keepattributes Signature
-keepattributes *Annotation*
-dontwarn okhttp3.**
-dontwarn retrofit2.**
-dontwarn com.google.gson.**

# --- GLIDE ---
-keep public class * extends com.bumptech.glide.module.AppGlideModule
-keep public class * extends com.bumptech.glide.module.LibraryGlideModule
-keep class com.bumptech.glide.GeneratedAppGlideModuleImpl { *; }
-dontwarn com.bumptech.glide.**

# --- MPANDROIDCHART ---
-keep class com.github.mikephil.charting.** { *; }
-dontwarn com.github.mikephil.charting.**

# --- VIEW BINDING ---
# Los ViewBinding se generan como clases finales con setters; R8 puede estirarlos
# sin problema, pero se conservan por seguridad al referenciarlos por reflexión
# en algunos adapters dinámicos.
-keep class com.gomezmart.app.databinding.** { *; }

# --- KTOR (REGLAS GENERADAS POR R8) ---
-dontwarn io.ktor.client.plugins.HttpTimeout$HttpTimeoutCapabilityConfiguration
-dontwarn io.ktor.client.plugins.HttpTimeout$Plugin
-dontwarn io.ktor.client.plugins.HttpTimeout
-dontwarn io.ktor.client.plugins.contentnegotiation.ContentNegotiation$Config
-dontwarn io.ktor.client.plugins.contentnegotiation.ContentNegotiation$Plugin
-dontwarn io.ktor.client.plugins.contentnegotiation.ContentNegotiation

# --- SUPABASE ---
-dontwarn io.github.jan.**
-dontwarn io.ktor.**

# --- Zxing (generador de códigos QR) ---
-dontwarn com.google.zxing.**

# --- HISTORIAL DEL ASESOR IA (Gson en SharedPreferences) ---
# Se serializa por reflexión: si R8 renombra los campos, el historial guardado por una versión
# anterior se lee con campos nulos al actualizar la app.
-keep class com.gomezmart.app.AiChatActivity$AiMessage { *; }

# --- NOMBRES DE FRAGMENTOS ---
# MainActivity decide si mostrar a Nexi según el nombre de la clase del fragmento activo
# (contains("Chat"), contains("Buyer"), ...): sin esto R8 los renombra y la regla deja de funcionar.
-keepnames class com.gomezmart.app.fragment.** extends androidx.fragment.app.Fragment

# --- GSON: TypeToken (CRÍTICO) ---
# Gson 2.10 no trae reglas para R8. Sin estas, R8 (modo completo) borra la firma genérica de
# `object : TypeToken<List<X>>() {}` y la app se cierra al entrar al marketplace con
# "TypeToken must be created with a type argument" (crash de la 1.5.65 en Play Store).
-keep,allowobfuscation,allowshrinking class com.google.gson.reflect.TypeToken
-keep,allowobfuscation,allowshrinking class * extends com.google.gson.reflect.TypeToken
-keepattributes Signature

# --- CAJA: movimientos guardados como JSON con Gson ---
# CashRegisterMath.Movement se guarda en Room como texto JSON: si R8 renombra sus campos, una
# actualización leería las cajas viejas con montos y conceptos vacíos.
-keep class com.gomezmart.app.cash.CashRegisterMath$Movement { *; }

# Memoria de Nexi: las tarjetas pendientes se guardan con Gson (NexiMemory.savePending)
-keepclassmembers class com.gomezmart.app.util.NexiInlineAction { <fields>; <init>(...); }
-keepclassmembers enum com.gomezmart.app.util.NexiInlineActionType { *; }
-keepclassmembers enum com.gomezmart.app.util.NexiActionStyle { *; }
