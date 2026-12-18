# ============================================================================
# R8 / ProGuard Rules
# Mode: Unused Code Shrinking + Bytecode Optimization (STRICTLY NO OBFUSCATION)
# ============================================================================

# ----------------------------------------------------------------------------
# 1. Obfuscation & Renaming Disablement
# ----------------------------------------------------------------------------
# Strictly prevent R8/ProGuard from obfuscating or renaming ANY class, method, or field name
-dontobfuscate

# Preserve stack traces, line numbers, parameter names, generic signatures, and inner class structures
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod,*Annotation*,Exceptions,RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,PermittedSubclasses,Record

# Preserve original source file names for crash reports
-renamesourcefileattribute SourceFile

# ----------------------------------------------------------------------------
# 2. Bytecode Optimization Configuration
# ----------------------------------------------------------------------------
# Strictly disable bytecode optimizations to prevent horizontal class merging, method inlining,
# and member rebinding bugs on ART/Dalvik (e.g. NoSuchMethodError / IllegalAccessError)
-dontoptimize

# ----------------------------------------------------------------------------
# 3. Android Components & Application Lifecycle
# ----------------------------------------------------------------------------
-keep class * extends android.app.Activity { <init>(...); }
-keep class * extends android.app.Service { <init>(...); }
-keep class * extends android.content.BroadcastReceiver { <init>(...); }
-keep class * extends android.content.ContentProvider { <init>(...); }
-keep class * extends android.app.Application { <init>(...); }
-keep class * extends android.view.View { <init>(...); }
-keep class * extends android.preference.Preference { <init>(...); }
-keep class * extends androidx.preference.Preference { <init>(...); }
-keep class * extends androidx.fragment.app.Fragment { <init>(...); }
-keep class * extends androidx.recyclerview.widget.RecyclerView$ViewHolder { <init>(...); }

# Keep native methods
-keepclasseswithmembernames class * {
    native <methods>;
}

# ----------------------------------------------------------------------------
# 4. BuildConfig Constants (R classes inlining enabled for R8)
# ----------------------------------------------------------------------------
-keep class **.BuildConfig { *; }

# ----------------------------------------------------------------------------
# 5. Sketchware Data Beans, Models & Core Packages
# ----------------------------------------------------------------------------
-keep class com.besome.sketch.beans.** { *; }
-keep class mod.** { *; }
-keep class dev.aldi.sayuti.** { *; }
-keep class a.a.a.** { *; }
-keep class next.sketchware.** { *; }
-keep class pro.sketchware.** { *; }

# ----------------------------------------------------------------------------
# 6. Gson & JSON Serialization Models, Parcelable & Serializable
# ----------------------------------------------------------------------------
-keepclassmembers class * {
    @com.google.gson.annotations.SerializedName <fields>;
}
-keep class com.google.gson.** { *; }

# Preserve standard Java serialization members without keeping whole classes/methods
-keepclassmembers class * implements java.io.Serializable {
    static final long serialVersionUID;
    private static final java.io.ObjectStreamField[] serialPersistentFields;
    private void writeObject(java.io.ObjectOutputStream);
    private void readObject(java.io.ObjectInputStream);
    java.lang.Object writeReplace();
    java.lang.Object readResolve();
}

-keep class * implements android.os.Parcelable {
    public static final android.os.Parcelable$Creator *;
    *;
}
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# ----------------------------------------------------------------------------
# 7. In-App Compilers & Runtime Tooling (StringFog, ASM, ECJ, D8/R8, ZipAlign, Signer)
# ----------------------------------------------------------------------------
-keep class com.github.megatronking.stringfog.** { *; }
-keep class org.objectweb.asm.** { *; }
-keep class org.eclipse.jdt.** { *; }
-keep class com.android.tools.r8.** { *; }
-keep class com.android.apksig.** { *; }
-keep class com.android.dx.** { *; }
-keep class com.android.dex.** { *; }
-keep class org.conscrypt.** { *; }
-keep class com.caverock.androidsvg.** { *; }
-keep class com.github.Iyxan23.zipalign.** { *; }
-keep class io.github.rosemoe.sora.** { *; }
-keep class kellinwood.security.zipsigner.** { *; }

# ----------------------------------------------------------------------------
# 8. Cryptographic Libraries (BouncyCastle, SCPKIX, Woodstox)
# ----------------------------------------------------------------------------
-keep class org.bouncycastle.** { *; }
-keep class org.spongycastle.** { *; }
-keep class com.fasterxml.woodstox.** { *; }
-keep class javax.xml.stream.** { *; }

# ----------------------------------------------------------------------------
# 9. Third-Party Consumer ProGuard Rules
# ----------------------------------------------------------------------------
-keep class androidx.** { *; }
-keep interface androidx.** { *; }
-dontwarn androidx.**
# Library editor: smali / baksmali (antlr runtime, StringTemplate debug helpers)
-dontwarn org.antlr.**
-dontwarn org.stringtemplate.**
-dontwarn antlr.**
-dontwarn com.android.tools.smali.**
-keep class com.google.android.material.** { *; }
-dontwarn com.google.android.material.**

# ----------------------------------------------------------------------------
# 10. Suppress Warnings for Optional Desktop JVM & Internal Third-Party Classes
# ----------------------------------------------------------------------------
-dontwarn org.eclipse.jdt.**
-dontwarn org.jaxen.**
-dontwarn org.jetbrains.annotations.**
-dontwarn org.slf4j.**
-dontwarn org.tukaani.xz.**
-dontwarn sun.misc.**
-dontwarn sun.reflect.**
-dontwarn sun.security.**
-dontwarn nbjavac.**
-dontwarn com.android.sdklib.**
-dontwarn org.jdom2.**
-dontwarn org.apache.commons.compress.**
-dontwarn org.codehaus.stax2.**
-dontwarn org.xmlpull.v1.**
-dontwarn org.kxml2.**

# Suppress optional Desktop Java SE packages and optional logger bridges
-dontwarn java.lang.module.**
-dontwarn java.rmi.**
-dontwarn javax.management.**
-dontwarn javax.naming.**
-dontwarn javax.script.**
-dontwarn javax.swing.**
-dontwarn kotlin.annotations.**
-dontwarn kotlinx.coroutines.internal.intellij.**
-dontwarn org.apache.log.**
-dontwarn org.apache.log4j.**
-dontwarn org.apache.logging.log4j.**

# ----------------------------------------------------------------------------
# 11. R8 Auto-Generated Missing Rules (Optional Desktop/Tools Classes)
# ----------------------------------------------------------------------------
-dontwarn a.a.a.IB
-dontwarn a.a.a.kB
-dontwarn a.a.a.lB
-dontwarn a.a.a.tB
-dontwarn aQute.**
-dontwarn com.android.tools.r8.**
-dontwarn com.google.auto.**
-dontwarn com.google.protobuf.**
-dontwarn com.ibm.icu.**
-dontwarn com.intellij.**
-dontwarn com.sun.**
-dontwarn java.applet.**
-dontwarn java.awt.**
-dontwarn java.beans.**
-dontwarn java.lang.Module
-dontwarn java.lang.management.**
-dontwarn kotlin.**
-dontwarn javassist.**

# ----------------------------------------------------------------------------
# 12. XML Parsers & DOM Interfaces (Prevent R8 Return Type Narrowing Crash)
# ----------------------------------------------------------------------------
-keep class javax.xml.parsers.** { *; }
-keep class javax.xml.transform.** { *; }
-keep interface org.w3c.dom.** { *; }
-keep interface org.xml.sax.** { *; }





# ----------------------------------------------------------------------------
# 13. TextMate engine (tm4e) & regex runtime
# The sora-editor language-textmate AAR vendors the tm4e engine under
# org.eclipse.tm4e.** (it is not a separate artifact). It is driven at runtime
# via Gson deserialization (languages.json, theme files) and joni/jcodings
# (Onigmo port) regex matching. R8 member shrinking breaks that in release
# builds, TextMateLanguage.create() fails, and the editor silently falls back
# to EmptyLanguage: the theme background still applies, but no token colors.
# ----------------------------------------------------------------------------
-keep class org.eclipse.tm4e.** { *; }
-keep class org.joni.** { *; }
-keep class org.jcodings.** { *; }
-dontwarn org.eclipse.tm4e.**
-dontwarn org.joni.**
-dontwarn org.jcodings.**

-keep class org.xml.sax.** { *; }
-keepclassmembers class org.xml.sax.** { *; }
-keep class org.xml.sax.helpers.** { *; }
-keepclassmembers class org.xml.sax.helpers.** { *; }
-keep class com.fasterxml.jackson.** { *; }
-keep class org.jetbrains.kotlin.ir.** { *; }

# ----------------------------------------------------------------------------
# 14. kotlinc (building Kotlin projects on the device)
# The Kotlin compiler and the IntelliJ core it embeds create many classes through
# reflection: PSI elements via their (ASTNode) constructors (KtStubElementType),
# extension points / services listed in META-INF XML files, @Argument fields of the
# compiler arguments, ... R8 can't see those uses and removes them in release builds
# ("Stub element type declaration for KtClass is missing required constructors").
# Keep the whole compiler instead of chasing single members.
# ----------------------------------------------------------------------------
-keep class org.jetbrains.kotlin.** { *; }
# Jetpack Compose compiler plugin for kotlinc (pro.sketchware.compose.ComposeSupport), found through service files
-keep class androidx.compose.compiler.plugins.** { *; }
-keep interface org.jetbrains.kotlin.** { *; }
-keep enum org.jetbrains.kotlin.** { *; }
-keep class com.intellij.** { *; }
-keep interface com.intellij.** { *; }
-keep class org.jetbrains.org.objectweb.asm.** { *; }
-keep class org.picocontainer.** { *; }
-keep class kotlin.** { *; }
-keep class kotlinx.collections.immutable.** { *; }
-keep class it.unimi.dsi.fastutil.** { *; }
-keep class org.jetbrains.annotations.** { *; }
-dontwarn org.jetbrains.kotlin.**
-dontwarn org.jetbrains.org.objectweb.asm.**
-dontwarn org.picocontainer.**
-dontwarn it.unimi.dsi.fastutil.**

# Embedded BlackBox engine (reflection on its own classes and on framework mirrors)
-keep class top.niunaijun.** { *; }
-keep class black.** { *; }
-keep class mirror.** { *; }
-keep class me.weishu.reflection.** { *; }
-keep class com.moandjiezana.toml.** { *; }
-keep @top.niunaijun.blackreflection.annotation.BClass class * { *; }
-keep @top.niunaijun.blackreflection.annotation.BClassName class * { *; }
-dontwarn top.niunaijun.**
-dontwarn black.**
-dontwarn mirror.**
-keep @top.niunaijun.blackreflection.annotation.BClassNameNotProcess class * { *; }
-keepclasseswithmembers class * {
    @top.niunaijun.blackreflection.annotation.* <methods>;
}
# Bcore's consumer rules keep com.android.** (sdklib's repository code references JAXB, not on Android)
-dontwarn javax.xml.bind.**

# Embedded Terminal Android (JNI callbacks from libtermux, reflection-free but keep it whole)
-keep class com.termux.** { *; }
-keep class com.example.ubuntuterminal.** { *; }
# Terminal's app lock uses FingerprintManager (still on devices, gone from compileSdk 37's android.jar)
-dontwarn android.hardware.fingerprint.**

# Shizuku (Logcat Android): newProcess is called by reflection
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-dontwarn rikka.shizuku.**

# Sketchware Arena: Git (JGit) - message bundles and transports are looked up by reflection
-keep class org.eclipse.jgit.** { *; }
-dontwarn org.eclipse.jgit.**
-dontwarn com.googlecode.javaewah.**
-dontwarn com.jcraft.jsch.**
-dontwarn org.ietf.jgss.**
-dontwarn javax.management.**
-dontwarn java.lang.management.**

# Sketchware Arena: unit tests - the projects' test classes are compiled against JUnit's real names
-keep class org.junit.** { *; }
-keep class junit.** { *; }
-keep class org.hamcrest.** { *; }
-dontwarn org.junit.**
-dontwarn junit.**

# Sketchware Arena: APK → Module (jadx) - passes / plugin options / export templates use reflection and
# getResource; its 9-patch decoder uses java.awt (replaced by an Android one before it is ever reached)
-keep class jadx.** { *; }
-dontwarn jadx.**
# jadx-kotlin-metadata reads @Metadata through kotlin-metadata-jvm (protobuf readers looked up by class)
-keep class kotlin.metadata.** { *; }
-dontwarn kotlin.metadata.**
# APK → Module, the other decompilers: CFR / Procyon / Vineflower / Fernflower find plugins, options and
# transformers by reflection; dex2jar's visitors too. Their JDK-only paths (java.lang.module, javax.lang.model,
# JRT) are never reached on Android
-keep class org.benf.cfr.reader.** { *; }
-keep class com.strobel.** { *; }
-keep class org.jetbrains.java.decompiler.** { *; }
-keep class org.vineflower.** { *; }
-keep class org.jetbrains.fernflower.** { *; }
-keep class com.googlecode.d2j.** { *; }
-keep class com.googlecode.dex2jar.** { *; }
-keep class javax.lang.model.element.Modifier { *; }
-dontwarn org.benf.cfr.**
-dontwarn com.strobel.**
-dontwarn org.jetbrains.java.decompiler.**
-dontwarn org.vineflower.**
-dontwarn org.jetbrains.fernflower.**
-dontwarn com.googlecode.d2j.**
-dontwarn com.googlecode.dex2jar.**
-dontwarn java.lang.module.**
-dontwarn javax.lang.model.**
-dontwarn java.awt.**
-dontwarn javax.imageio.**
