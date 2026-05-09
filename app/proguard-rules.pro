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
-keepclassmembers class com.example.chat.infra.localtool.** {
    public *;
}

# 保留注解类
-keep class com.example.chat.infra.localtool.anno.** { *; }

# 保留带有 @ToolParam 和 @DangerousOp 注解的方法
-keepclassmembers class * {
    @com.example.chat.infra.localtool.anno.ToolParam *;
    @com.example.chat.infra.localtool.anno.DangerousOp *;
}

# 保留参数名（用于反射获取参数名）
-keepattributes RuntimeVisibleParameterAnnotations,RuntimeInvisibleParameterAnnotations

# 保留方法参数名（需要配合 -parameters 编译选项）
-keepattributes MethodParameters
