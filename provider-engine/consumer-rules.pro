# Keep kotlinx.serialization serializers for reusable provider models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.vertex.providerengine.models.**$$serializer { *; }
-keepclassmembers class com.vertex.providerengine.models.** {
    *** Companion;
}
-keepclasseswithmembers class com.vertex.providerengine.models.** {
    kotlinx.serialization.KSerializer serializer(...);
}
