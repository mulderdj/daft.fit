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
