# Keep BLE & protocol classes
-keep class com.example.virvolt.ble.** { *; }
-keep class com.example.virvolt.models.** { *; }

# Keep Room database
-keep class * extends androidx.room.RoomDatabase

# Keep osmdroid map engine
-keep class org.osmdroid.** { *; }
