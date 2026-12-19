# Preserve line numbers and anonymized source file names so DiagnosticsLogger crash logs
# from R8 release builds can be symbolicated using mapping.txt.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Standard R8 enum rules in proguard-android-optimize.txt cover SpeedUnit/AltUnit/CockpitTheme.
