# R8 rules on top of proguard-android-optimize.txt and those the libraries bring along.

# Readable stack traces: scripts and logcat show file names and line numbers (mapping.txt has the rest)
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# --- kotlinx.serialization ---
# Serializers are looked up through the companion object of the @Serializable classes
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault,InnerClasses,Signature
-dontnote kotlinx.serialization.**

-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-if @kotlinx.serialization.Serializable class ** {
    static **$* *;
}
-keepclassmembers class <2>$<3> {
    kotlinx.serialization.KSerializer serializer(...);
}
-if @kotlinx.serialization.Serializable class ** {
    public static ** INSTANCE;
}
-keepclassmembers class <1> {
    public static <1> INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers class com.tunjayoff.grawd.**$$serializer { *; }

# --- OkHttp / TLS ---
# Optional TLS providers that OkHttp looks for by name; Android has its own
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn org.codehaus.mojo.animal_sniffer.*
-dontwarn javax.annotation.**
# Resolved by name to match the suffix list
-keeppackagenames okhttp3.internal.publicsuffix.*
-adaptresourcefilenames okhttp3/internal/publicsuffix/PublicSuffixDatabase.gz
# The certificate pinning of the paired workstation: Android calls these checks through reflection
-keepclassmembers class * implements javax.net.ssl.X509TrustManager {
    public *** checkServerTrusted(...);
    public *** checkClientTrusted(...);
    public *** getAcceptedIssuers();
}

# --- Coroutines ---
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}

# --- Compose ---
# Nothing to add: the runtime, ui and animation libraries ship their own rules, including the removal of
# the source information that only tools need. See build/outputs/mapping/release/configuration.txt.
