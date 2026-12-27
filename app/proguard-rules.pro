# Keep SystemProperties reflection usage safe if minification is ever enabled
-keepclassmembers class android.os.SystemProperties {
    public static java.lang.String get(java.lang.String, java.lang.String);
}
