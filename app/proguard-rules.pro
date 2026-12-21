-keep class libv2ray.** { *; }
-keep class hev.htproxy.** { *; }
-keepclasseswithmembers class * {
    native <methods>;
}
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
