# Keep JNI native methods and host callback used by libpsquickjs.so
-keep class dev.tanzir.pocketserver.functions.QuickJsNative { *; }
-keep interface dev.tanzir.pocketserver.functions.QuickJsNative$HostCallback { *; }
