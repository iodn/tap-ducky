# LiteRT-LM calls Kotlin classes and callbacks by name from JNI.
-keep class com.google.ai.edge.litertlm.** { *; }

# The framework calls BluetoothGattServerCallback.onConnectionUpdated by
# virtual dispatch. It is hidden from compileSdk 36, so R8 cannot infer the
# override; keep the exact name and signature for release builds.
-keepclassmembers class * extends android.bluetooth.BluetoothGattServerCallback {
    public void onConnectionUpdated(android.bluetooth.BluetoothDevice, int, int, int, int);
}
