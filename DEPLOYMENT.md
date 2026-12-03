# GitHub Releases and the Nagi website

Nagi's static download website is in `site/`. It can be imported into Vercel with `site` as the Root Directory. The site reads the public repository slug from `site/config.js`; it needs no database or secret environment variables.

## Build checks

`.github/workflows/check.yml` builds Windows x86_64, Linux x86_64, and macOS Apple silicon and Intel targets on pushes to `main` and pull requests. These builds use the committed Cargo lockfile and do not publish releases or deploy the website.

## Releases

Push a stable version tag such as `v0.7.0` to start `.github/workflows/release.yml`. The workflow synchronizes the app's package version and lockfile entry to the tag, builds with locked dependencies, then publishes a GitHub Release containing `Nagi-Installer.exe` for Windows, `Nagi-Linux-x86_64.tar.gz` for Linux, and `Nagi-Android-v<version>.apk` for Android. The Linux archive targets x86_64 with WebKitGTK 4.1.

The workflow also builds and packages macOS Apple silicon and Intel versions for validation. The macOS app is unsigned and not notarized, so it is not attached to the public release.

## Updates

GitHub builds embed the repository slug. At startup, Nagi checks the latest stable release and offers the matching Windows or Linux asset. The download opens in the default browser; the user runs the installer or extracts the Linux archive and launches `install.sh`. Updates are never installed silently. A local build without `NAGI_GITHUB_REPOSITORY` cannot check GitHub Releases.

## Vercel

Set the project's Root Directory to `site`. The static site uses `site/config.js` to locate GitHub Releases. A GitHub release does not automatically deploy the Vercel website; Vercel deploys when its connected Git branch changes or when a deployment is triggered in Vercel.
