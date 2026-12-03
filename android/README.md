# Nagi for Android

This Android app is a native WebView browser shell. It reuses Nagi's toolbar, home page, localization, and Firebase configuration while using Android System WebView for site rendering.

## Build a test APK on Windows

1. Install Android SDK Platform 36 and Build Tools 36.0.0, then accept the Android SDK licenses.
2. Install JDK 17 or newer and set `JAVA_HOME`.
3. From PowerShell in this folder, run `./build-apk.ps1`.
4. Install `output/Nagi-Android-v0.7.0.apk` on the phone. Android may ask to allow installation from the app used to open the APK.

The GitHub release workflow builds an APK from the release tag and attaches it as Nagi-Android-v<version>.apk. Release APKs use a temporary debug signing key for testing; a stable private key must be configured before seamless installs over an existing version can be supported. A Google Play release also needs Play review.

The Proton VPN button opens the Proton VPN Android app when installed. Nagi does not control Proton's connection state or server selection from Android.
