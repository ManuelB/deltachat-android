# native methods
-keep class com.b44t.messenger.** { * ; }

# Keep metadata needed by the JSON parser
-keep class chat.delta.rpc.** { * ; }
-keepattributes *Annotation*,EnclosingMethod,Signature
-keepnames class com.fasterxml.jackson.** { *; }

# unused SealedData constructor needed by JsonUtils
-keep class org.thoughtcrime.securesms.crypto.KeyStoreHelper* { *; }

-dontwarn com.google.firebase.analytics.connector.AnalyticsConnector

# Keep WebRTC classes
-keep class org.webrtc.** { *; }
-keepclassmembers class org.webrtc.** { *; }
-keepattributes InnerClasses

# WorkManager-related rules
-keep class * extends androidx.room.RoomDatabase { *; }

# Temporary fix until we upgrade AGP that comes with patched https://issuetracker.google.com/issues/562960348
# Keep LogSessionId class and related classes
-keep class android.media.metrics.LogSessionId { *; }
-keep class android.media.metrics.** { *; }
# Keep Media3 classes that use reflection
-keep class androidx.media3.** { *; }
-dontwarn android.media.metrics.**

# Ed25519 library of the Solana wallet: only used on desktop JVMs for decoding X.509 keys
-dontwarn sun.security.x509.X509Key

# Reading passports by NFC: JMRTD, SCUBA and Bouncy Castle look up classes by name
-keep class org.jmrtd.** { *; }
-keep class net.sf.scuba.** { *; }
-keep class org.bouncycastle.** { *; }
-dontwarn org.jmrtd.**
-dontwarn net.sf.scuba.**
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**

# ML Kit (text recognition for the machine readable zone of passports) finds its components
# by instantiating the registrars named in the manifest by reflection.
# Without their constructors, TextRecognition.getClient() throws a NullPointerException.
-keep class * implements com.google.firebase.components.ComponentRegistrar {
    <init>();
}

# LiteRT-LM, which runs the language model on the device: its native code calls back by name
-keep class com.google.ai.edge.litertlm.** { *; }
-keep class com.google.ai.edge.litert.** { *; }
