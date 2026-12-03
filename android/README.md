# Nagi for Android

This Android app is a native WebView browser shell. It reuses Nagi's toolbar, home page, localization, and Firebase configuration while using Android System WebView for site rendering.

## Build a test APK on Windows

1. Install Android SDK Platform 36 and Build Tools 36.0.0, then accept the Android SDK licenses.
2. Install JDK 17 or newer and set `JAVA_HOME`.
3. From PowerShell in this folder, run `./build-apk.ps1`.
4. Install `output/Nagi-Android-v0.6.0.apk` on the phone. Android may ask to allow installation from the app used to open the APK.

The debug APK is signed with the local Android debug key for testing. A release build intended for publication needs a private release signing key and a Google Play review.

The Proton VPN button opens the Proton VPN Android app when installed. Nagi does not control Proton's connection state or server selection from Android.
