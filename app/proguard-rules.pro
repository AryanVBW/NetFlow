# ── NetFlow ProGuard / R8 rules ────────────────────────────────────────────────

# ── General ────────────────────────────────────────────────────────────────────
-keepattributes Signature
-keepattributes *Annotation*
-keepattributes SourceFile,LineNumberTable
-keepattributes EnclosingMethod
-keepattributes InnerClasses
-renamesourcefileattribute SourceFile

# ── Kotlin ─────────────────────────────────────────────────────────────────────
-dontwarn kotlin.**
-keep class kotlin.Metadata { *; }

# ── Room ───────────────────────────────────────────────────────────────────────
# Room generates code for DAOs and entities; the database class is created reflectively.
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-dontwarn androidx.room.paging.**

# ── SQLCipher ──────────────────────────────────────────────────────────────────
# The AAR ships its own consumer rules (JNI classes); nothing else is accessed reflectively.
-dontwarn net.zetetic.database.**

# ── Gson ───────────────────────────────────────────────────────────────────────
# Only String arrays, the tree API (JsonParser / JsonArray) and the streaming JsonWriter are
# used: no app classes are (de)serialised reflectively.
-dontwarn sun.misc.**
-keep class com.google.gson.stream.** { *; }

# ── Hilt / Dagger ─────────────────────────────────────────────────────────────
-dontwarn dagger.hilt.**

# ── WorkManager ────────────────────────────────────────────────────────────────
# Workers are instantiated by class name from the WorkManager database.
-keep class * extends androidx.work.ListenableWorker {
    <init>(android.content.Context, androidx.work.WorkerParameters);
}

# ── DataStore ──────────────────────────────────────────────────────────────────
-keepclassmembers class * extends androidx.datastore.preferences.protobuf.GeneratedMessageLite {
    <fields>;
}

# ── Coroutines ─────────────────────────────────────────────────────────────────
-dontwarn kotlinx.coroutines.**
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}

# ── Compose ────────────────────────────────────────────────────────────────────
-dontwarn androidx.compose.**
