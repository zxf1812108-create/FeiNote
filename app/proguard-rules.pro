# Keep Room entities, enums, and Gson backup models
-keep class com.feiji.bulletnotes.data.** { *; }

# Keep generic signatures & Gson TypeToken subclasses for R8 full mode
-keepattributes Signature
-keepattributes *Annotation*
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken

# Keep Argon2kt JNI bindings for R8 release builds
-keep class com.lambdapioneer.argon2kt.** { *; }

# Keep SQLCipher JNI bindings & native method signatures for R8 release builds
-keep class net.zetetic.database.** { *; }
-keep,includedescriptorclasses class net.zetetic.database.sqlcipher.** { *; }

