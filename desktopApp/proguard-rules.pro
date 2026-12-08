# The optimizer cannot rewrite LocalVariableTable correctly: it either collapses
# two of Kotlin's inlined $completion entries into byte-identical duplicates, or
# leaves a long's second slot past max_locals. Either is a ClassFormatError when
# the class is parsed, and turning single optimizations off only swaps one shape
# for the other, so the table is dropped instead.
#
# ProGuard filters attributes only while obfuscating, so that step has to run
# for -keepattributes to apply at all; -keepnames then keeps every name intact.
# LocalVariableTable and LocalVariableTypeTable are deliberately absent below.
-keepnames class ** { *; }
-keeppackagenames **
-keepattributes Signature,Exceptions,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable,*Annotation*,PermittedSubclasses,Record,MethodParameters

# JVM enum lookup accesses values() reflectively, even when Kotlin callers
# enumerate through entries. Keep the enum methods required by reflection.
-keepclassmembers,allowoptimization enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Kotlin serialization resolves generated serializers through companion objects
# reflectively, named ones via getDeclaredClasses, which InnerClasses covers.
-keepclasseswithmembers class **.*$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}
-if class **.*$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers class <1>.<2> {
    <1>.<2>$Companion Companion;
}

# JNA's native dispatcher resolves private core methods and fields by JNI name.
# Keep only the top-level core package (not com.sun.jna.platform.**) intact,
# while preserving application-defined native interfaces and structures below.
-keep,allowobfuscation class com.sun.jna.* { *; }
-keepclassmembers interface * extends com.sun.jna.Library { <methods>; }
-keepclassmembers interface * extends com.sun.jna.Callback { <methods>; }

# JNA looks up a Callback's method reflectively, so no bytecode references it
# and shrinking removes it.
-keepclassmembers class * implements com.sun.jna.Callback { <methods>; }
-keepclassmembers class * extends com.sun.jna.Structure { <fields>; }

# JNA instantiates a NativeMapped (PointerType, IntegerType) reflectively to
# convert native return values, and a Structure the same way, both through a
# public no-arg constructor. Nothing in the bytecode calls those constructors,
# so shrinking removes them and JNA fails with "requires a public no-arg
# constructor" on the first native call.
-keepclassmembers class * implements com.sun.jna.NativeMapped {
    <init>();
}
-keepclassmembers class * extends com.sun.jna.Structure {
    <init>();
}

# D-Bus discovers its native transport with ServiceLoader and reflects over
# wire interfaces, signals, errors, containers, and serializable values.
-keepattributes Signature
-keep,allowoptimization class org.freedesktop.dbus.transport.jre.NativeTransportProvider {
    public <init>();
}
-keep,allowoptimization class org.freedesktop.dbus.errors.** {
    public <init>(java.lang.String);
}
-keep,allowoptimization interface * extends org.freedesktop.dbus.interfaces.DBusInterface {
    <methods>;
}
-keep,allowoptimization class * extends org.freedesktop.dbus.messages.DBusSignal {
    <init>(...);
}
-keepclassmembers,allowoptimization class * extends org.freedesktop.dbus.Container {
    @org.freedesktop.dbus.annotations.Position <fields>;
}
-keepclassmembers,allowoptimization class * implements org.freedesktop.dbus.interfaces.DBusSerializable {
    public java.lang.Object[] serialize();
    public void deserialize(...);
}

# ImageIO and SQLite providers are loaded from META-INF/services. SQLite's
# native library also resolves the classes below by hard-coded JNI names, and
# SQLiteConfigFactory enumerates its implementations through Class reflection.
-keep,allowoptimization class com.github.jaiimageio.impl.**.*Spi {
    public <init>();
}
-keep,allowoptimization class org.sqlite.JDBC {
    public <init>();
}
-keep enum org.sqlite.SQLiteConfigFactory { *; }
-keep class org.sqlite.core.NativeDB { *; }
-keep class org.sqlite.Function { *; }
-keep class org.sqlite.Function$** { *; }
-keep class org.sqlite.Collation { *; }
-keep class org.sqlite.BusyHandler { *; }
-keep class org.sqlite.ProgressHandler { *; }
-keep class org.sqlite.core.DB$ProgressObserver { *; }

# Coil registers its network fetcher through META-INF/services, and Ktor finds
# its engine the same way. ProGuard copies the service files but no bytecode
# references the classes they name, so shrinking drops them and the JDK's
# ServiceLoader then fails with a ServiceConfigurationError.
-keep,allowoptimization class * implements coil3.util.FetcherServiceLoaderTarget {
    public <init>();
}
-keep,allowoptimization class * implements coil3.util.DecoderServiceLoaderTarget {
    public <init>();
}
-keep,allowoptimization class * implements io.ktor.client.HttpClientEngineContainer {
    public <init>();
}

# LinkExtractor uses EnumSet.allOf(), so LinkType must remain an enum after
# optimization. No other AutoLink classes use reflection.
-keep enum org.nibor.autolink.LinkType { *; }

# Preserve Kotlin's sealed-subclass metadata for the persisted vault filters.
# ProGuard 7.8 otherwise rewrites the permitted-subclasses relationship into
# an invalid hierarchy when the vault screen initializes.
-keep class com.artemchep.keyguard.common.model.DFilter { *; }
-keep class com.artemchep.keyguard.common.model.DFilter$** { *; }

# ProGuard 7.8 drops App from VaultUriIcon's permitted subclasses while
# retaining the interface, so loading it crashes the vault item details screen.
-keep class com.artemchep.keyguard.feature.home.vault.model.VaultUriIcon { *; }
-keep class com.artemchep.keyguard.feature.home.vault.model.VaultUriIcon$** { *; }

# ProGuard 7.8 can produce invalid return bytecode when optimizing Compose's
# generated Desktop paragraph factory. Keep shrinking enabled for the class,
# but preserve its method bodies.
-keep,allowshrinking,allowobfuscation class androidx.compose.ui.text.ParagraphKt__ActualParagraph_skikoKt { *; }

# ProGuard 7.8 can also generate an invalid covariant return bridge for Okio's
# Kotlin buffer(Source) factory. Allow unused classes to be removed, but keep
# the remaining method bodies intact.
-keep,allowshrinking,allowobfuscation class okio.Okio__OkioKt { *; }

# The SSH and GPG helper processes share this desktop IPC transport. ProGuard
# 7.8 changes its authentication/session behavior when optimizing the package.
# This protects 205 shared transport classes instead of all 545 agent classes.
-keep,allowshrinking,allowobfuscation class com.artemchep.keyguard.common.service.agent.** { *; }
-keep,allowshrinking,allowobfuscation class com.artemchep.keyguard.common.service.sshagent.SshAgentPacketSessionKt { *; }
-keep,allowshrinking,allowobfuscation class com.artemchep.keyguard.common.service.sshagent.SshAgentPacketSessionKt$* { *; }
-keep,allowshrinking,allowobfuscation class com.artemchep.keyguard.common.service.sshagent.SshAgentProtoCodec { *; }
-keep,allowshrinking,allowobfuscation class com.artemchep.keyguard.common.service.gpgagent.GpgAgentPacketSessionKt { *; }
-keep,allowshrinking,allowobfuscation class com.artemchep.keyguard.common.service.gpgagent.GpgAgentPacketSessionKt$* { *; }
-keep,allowshrinking,allowobfuscation class com.artemchep.keyguard.common.service.gpgagent.GpgAgentProtoCodec { *; }

# The native channel under that transport. Its JNI library binds to
# NativeAgentIpcJni by name, and its calls block, cancel and close across
# threads. Keep its method bodies as written, as for the transport above.
-keep,allowshrinking,allowobfuscation class com.artemchep.keyguard.util.agentipc.** { *; }

# The native drag bridges call these back by JNI name and signature, so no
# bytecode calls them. Keep each method and its exact signature.
-keepclassmembers class * implements com.artemchep.desktop.NativeDragCallbacks { <methods>; }
-keepclassmembers class * implements com.artemchep.desktop.MacFilePromiseReader { <methods>; }
-keepclassmembers class * implements com.artemchep.desktop.WindowsVirtualFileReader { <methods>; }
-keepclassmembers class com.artemchep.desktop.WindowsVirtualFileEntry { <methods>; }
# The Windows package identity bridge is looked up by its JNI export name.
-keepclasseswithmembernames class com.artemchep.desktop.WindowsPackageIdentityJni { native <methods>; }
# The native library of device-to-device sync binds to NativeWebrtcJni by
# name, and WebRTC calls block, poll and close across threads. Keep its method
# bodies as written, as for agent IPC above.
-keep,allowshrinking,allowobfuscation class com.artemchep.keyguard.util.webrtc.** { *; }
# Nucleus native libraries (tray, dark mode) call back into these by JNI name
# and signature, so no bytecode calls them. The first two rules follow
# Nucleus's own ProGuard defaults; the rest are the tray's callback interfaces.
-keep class dev.nucleusframework.**Bridge { *; }
-keep class dev.nucleusframework.core.runtime.JniExceptionReporter {
    public static void report(java.lang.Throwable);
}
-keep interface dev.nucleusframework.tray.internal.linux.LinuxNativeBridge$ClickCallback { <methods>; }
-keep interface dev.nucleusframework.tray.internal.macos.MacNativeBridge$ThemeChangeCallback { <methods>; }
-keepclassmembers class * implements dev.nucleusframework.tray.internal.linux.LinuxNativeBridge$ClickCallback { <methods>; }
-keepclassmembers class * implements dev.nucleusframework.tray.internal.macos.MacNativeBridge$ThemeChangeCallback { <methods>; }

# OkHttp supports optional TLS providers and GraalVM native-image integrations
# that are not part of the Desktop application runtime.
-dontwarn org.graalvm.nativeimage.**
-dontwarn com.oracle.svm.core.annotate.**
-dontwarn org.bouncycastle.jsse.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
