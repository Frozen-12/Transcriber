# JNA interfaces are accessed via reflection
-keep class com.frozen12.transcriber.engine.TinyAsrC { *; }
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.* { public *; }
-dontwarn java.awt.**
