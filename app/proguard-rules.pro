# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class app.pelletofen.**$$serializer { *; }
-keepclassmembers class app.pelletofen.** { *** Companion; }
-keepclasseswithmembers class app.pelletofen.** { kotlinx.serialization.KSerializer serializer(...); }

# Retrofit / OkHttp
-keepattributes Signature, Exceptions
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-keep,allowobfuscation,allowshrinking interface retrofit2.Call
-keep,allowobfuscation,allowshrinking class retrofit2.Response
-keep,allowobfuscation,allowshrinking class kotlin.coroutines.Continuation
-if interface * { @retrofit2.http.* <methods>; }
-keep,allowobfuscation interface <1>

# Tink
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**

# Demo register map resource
-keep class app.pelletofen.core.demo.DemoStove { *; }

# Cloud API: keep the Retrofit interface with its generic signatures (suspend + Response<JsonElement>)
-keep interface app.pelletofen.cloud.AguaApi { *; }
-keep class kotlinx.serialization.json.JsonElement
-keep class kotlinx.serialization.json.JsonObject
