# RootEncoder 2.8.2 logs AMF command objects through android.util.Log.
# Those objects can contain the RTMP stream name (the private stream key).
# Remove Android Log calls in every app variant to prevent credentials leaking to Logcat.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static int wtf(...);
}
