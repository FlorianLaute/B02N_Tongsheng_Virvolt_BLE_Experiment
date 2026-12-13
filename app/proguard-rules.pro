# Keep BLE & protocol classes
-keep class com.example.virvolt.ble.** { *; }
-keep class com.example.virvolt.models.** { *; }

# Keep Room database & Kotlinx Serialization backup models
-keep class * extends androidx.room.RoomDatabase
-keep class com.example.virvolt.data.local.** { *; }

# Keep osmdroid map engine
-keep class org.osmdroid.** { *; }
