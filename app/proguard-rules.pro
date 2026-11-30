# JNI: a ponte Rust referencia os nomes dos métodos nativos — manter intactos.
-keep class com.tvbrowser.adblock.AdBlockEngine { *; }

# Media3/ExoPlayer já traz consumer rules próprios via AAR.
-dontwarn org.checkerframework.**
