# No GMS Rule (GMS-Free AOSP / YaOS / Salyut TV Compatibility)

1. Dependencies from `com.google.android.gms.*`, `com.google.firebase.*`, and `com.google.android.play.*` are STRICTLY FORBIDDEN across all modules.
2. The APK must run cleanly on AOSP Android TV devices without Google Play Services (including Yandex YaOS and Sber Salyut TV).
3. Automated enforcement: `./gradlew verifyNoGms` inspects all resolved runtime and compile classpaths and fails the build if any prohibited group is present.
4. Any new third-party dependency must be verified to have zero transitive GMS/Firebase artifacts.
