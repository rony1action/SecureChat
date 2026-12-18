# Preserve line numbers and filenames for readable crash diagnostics
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Required by Firebase Firestore model POJOs and Kotlin reflection metadata
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*
-keep class com.securechat.app.data.model.** { *; }
-keepclassmembers class com.securechat.app.data.model.** { *; }

# Keep Google Play Services / Firebase classes accessed dynamically
-keep class com.google.firebase.firestore.** { *; }
-keep class com.google.firebase.auth.** { *; }
-keep class com.google.firebase.messaging.** { *; }
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**

# Keep WebRTC native JNI bindings and signaling callbacks
-keep class org.webrtc.** { *; }
-keepclassmembers class org.webrtc.** { *; }
-dontwarn org.webrtc.**

# Keep Lottie JSON model / Compose hooks
-keep class com.airbnb.lottie.** { *; }

# Keep AndroidX Emoji2 EmojiPicker reflection views
-keep class androidx.emoji2.emojipicker.** { *; }

# Keep DataStore / Protobuf generated classes
-keepclassmembers class * extends androidx.datastore.preferences.protobuf.GeneratedMessageLite { *; }

# Keep WorkManager / Room / Startup / InstallReceiver / Background CallForegroundService entry points
# Under AGP 9 R8 full mode, keep constructors explicitly for reflection-instantiated classes.
-keep class * extends androidx.room.RoomDatabase {
    <init>();
}
-keep class androidx.work.impl.WorkDatabase_Impl { *; }
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.startup.Initializer {
    <init>();
}
-keep class androidx.work.WorkManagerInitializer { *; }
-keep class androidx.work.impl.background.** { *; }
-keep class com.securechat.app.update.UpdateWorker { *; }
-keep class com.securechat.app.update.InstallReceiver { *; }
-keep class com.securechat.app.service.CallForegroundService { *; }
-keep class com.securechat.app.service.NotificationReplyReceiver { *; }
