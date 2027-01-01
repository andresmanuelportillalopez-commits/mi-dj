# Room / Media3 / WorkManager / Compose traen sus propias reglas.
# Mantener nombres de entidades para depuración de errores en registros.
-keepattributes SourceFile,LineNumberTable
-keep class com.midj.app.data.** { *; }
-keep class com.midj.core.classify.** { *; }
-keep class com.midj.core.filter.** { *; }
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
