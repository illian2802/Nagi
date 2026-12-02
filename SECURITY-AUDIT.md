# Nagi security and reliability notes

This document records the current design limits and the follow-up fixes made after the 0.5.0 source review. It is not a penetration test or a guarantee that every defect has been found.

## Data and privacy

- Browser profile data is stored locally in the operating system's per-user application-data directory. It includes WebView cookies and site data, bookmarks, history, preferences, and download metadata.
- Windows password prompts and autofill are provided by WebView2. Nagi does not implement a separate encrypted password vault; password saving is unavailable in the macOS and Linux builds.
- Browsing history and bookmarks are local files. They are not synchronized or encrypted by Nagi.
- Nagi accounts use Firebase Authentication. Only bookmarks and browser preferences are synchronized through Firestore; passwords, browsing history, cookies, and downloads stay local. The Firebase refresh token is stored in the operating system credential store where available.
- Firestore access is restricted by `firestore.rules` to the authenticated user's own UID path. These rules must be published in the Firebase Console before account sync works. The Firebase Web API key in the app config is public project identification, not a private credential; Firestore rules remain the access boundary.
- Updates are checked against GitHub Releases. The user opens and installs an offered update; Nagi does not silently install executable files.
- The update URL is restricted to the configured GitHub repository and the expected platform asset path.
- The ad blocker is a small list of known advertising and tracking hosts on Windows. It is not a full filter-list engine. The control is hidden on macOS and Linux, where blocking is not implemented.

## Reliability changes

- JSON profile files are written through a temporary file and replacement to reduce the chance that an interrupted save destroys the previous copy.
- Invalid JSON profile files are moved aside as recovery copies before Nagi falls back to defaults.
- Inactive Windows WebView2 tabs are assigned the low memory usage target when switching tabs.
- Release builds use the committed dependency lockfile after synchronizing the app package version with the release tag.
- The regular build workflow compiles Windows, Linux, and macOS targets. A successful build does not replace interactive testing on each operating system.

## Remaining limitations

- Memory use depends on WebView engine processes and the sites open. Nagi does not enforce a 500 MB cap.
- macOS and Linux do not have Nagi-managed password saving or the built-in ad blocker.
- The macOS app is unsigned and not notarized, and is not attached to public releases.
- Linux releases target x86_64 systems with WebKitGTK 4.1. Other architectures and distributions need separate validation.
- A green CI build only confirms compilation; it does not verify toolbar behavior in Linux desktop environments or virtual machines.
- Nagi does not yet provide account deletion or a web-based account recovery flow beyond Firebase password reset email.

## Review scope

The review covers the Rust browser app, the update flow, profile persistence, release workflows, and the static download site. Automated security and platform behavior checks must be run separately before calling a release fully verified.
