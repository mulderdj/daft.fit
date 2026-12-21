# Preserve Room generated implementations and bundled SQLite JNI bindings
-keep class * extends androidx.room.RoomDatabase { *; }
-keep class **_Impl { *; }
-keep class androidx.sqlite.driver.bundled.** { *; }
-keepclasseswithmembernames class androidx.sqlite.driver.bundled.** { native <methods>; }

# Preserve secp256k1-kmp JNI bindings
-keep class fr.acinq.secp256k1.** { *; }
-keepclasseswithmembernames class fr.acinq.secp256k1.** { native <methods>; }

# Do NOT keep org.bouncycastle.** wholesale so R8 strips unused BC packages!
# Only suppress warnings for optional JCA/JDK/platform references inside bcprov.
-dontwarn org.bouncycastle.jsse.**
-dontwarn org.bouncycastle.pqc.**
-dontwarn org.openjsse.**
-dontwarn javax.naming.**
-dontwarn java.lang.management.**

# Preserve Kable startup initializer and foreground RideService
-keep class com.juul.kable.KableInitializer { *; }
-keep class fit.daft.hardware.service.RideService { *; }

# --- Slice 10: rules for code the real app shell now reaches ---

# Java-WebSocket (phone link server on Android): reflective SSL/extension wiring.
-keep class org.java_websocket.** { *; }
-dontwarn org.java_websocket.**

# Ktor client + OkHttp engine: engine discovered via ServiceLoader; optional JVM/Conscrypt refs.
-keep class io.ktor.client.engine.okhttp.OkHttpEngineContainer { *; }
-dontwarn io.ktor.**
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.slf4j.**

# MapLibre native: JNI looks up Java peers by name.
-keep class org.maplibre.android.** { *; }
-keepclasseswithmembernames class org.maplibre.** { native <methods>; }
-dontwarn org.maplibre.**

# Kable: Android BLE callbacks reached through the framework.
-keep class com.juul.kable.** { *; }
-dontwarn com.juul.kable.**

# kotlinx.serialization: keep generated serializers and companions of @Serializable classes.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class fit.daft.**$$serializer { *; }
-keepclassmembers class fit.daft.** {
    *** Companion;
}
-keepclasseswithmembers class fit.daft.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# WorkManager instantiates the worker by class name.
-keep class fit.daft.app.DaftBackgroundWorker { <init>(...); }
