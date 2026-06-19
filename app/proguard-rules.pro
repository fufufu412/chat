# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# SparkChain SDK
-keep class com.iflytek.sparkchain.** {*;}
-keep class com.iflytek.sparkchain.**

# Doubao TTS SDK (Volcengine)
-keep class com.bytedance.speech.speechengine.SpeechEngineImpl {*;}

# ============================================
# Tool Invoker - 动态工具调用器
# ============================================

# 保留所有工具类及其方法名（防止反射调用失败）
-keepclassmembers class com.example.chat.infra.cli.** {
    public *;
}

# 保留注解类
-keep class com.example.chat.infra.cli.anno.** { *; }

# 保留带有 @ToolParam 和 @DangerousOp 注解的方法
-keepclassmembers class * {
    @com.example.chat.annotations.ToolParam *;
    @com.example.chat.infra.cli.anno.DangerousOp *;
}

# 保留参数名（用于反射获取参数名）
-keepattributes RuntimeVisibleParameterAnnotations,RuntimeInvisibleParameterAnnotations

# 保留方法参数名（需要配合 -parameters 编译选项）
-keepattributes MethodParameters

# ============================================
# 安全加固规则
# ============================================

# 保留必要注解
-keepattributes *Annotation*
-keepattributes SourceFile,LineNumberTable

# Hilt/Dagger
-keep class dagger.hilt.** { *; }
-keep class javax.inject.** { *; }
-keep,allowobfuscation,allowshrinking class * extends dagger.hilt.android.internal.managers.ComponentSupplier

# Retrofit - 只保留接口方法
-keep interface retrofit2.Call { *; }
-keepclassmembers,allowshrinking,allowobfuscation interface * {
    @retrofit2.http.* <methods>;
}

# Gson - 只保留序列化字段
-keepclassmembers class * {
    @com.google.gson.annotations.SerializedName <fields>;
}

# Room
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { <fields>; }

# Kotlinx Serialization
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Coroutines
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}

# 彻底移除日志（Release）
-assumenosideeffects class android.util.Log {
    public static *** d(...);
    public static *** v(...);
    public static *** i(...);
    public static *** w(...);
}

# 移除 println
-assumenosideeffects class kotlin.io.ConsoleKt {
    public static *** println(...);
}

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase

# Ktor
-keep class io.ktor.** { *; }
-keep class kotlinx.coroutines.** { *; }
-dontwarn java.lang.management.ManagementFactory
-dontwarn java.lang.management.RuntimeMXBean

# Coil
-keep class coil.** { *; }

# 高德地图
-keep class com.amap.api.** { *; }
-keep class com.autonavi.** { *; }

# Sherpa-onnx
-keep class com.k2fsa.sherpa.** { *; }

# MinIO
-keep class io.minio.** { *; }
-dontwarn io.minio.**

# Nacos
-keep class com.alibaba.nacos.** { *; }
-dontwarn com.alibaba.nacos.**
-dontwarn javax.management.**
-dontwarn javax.naming.**

# kaml (YAML 解析)
-keep class com.charleskorn.kaml.** { *; }
