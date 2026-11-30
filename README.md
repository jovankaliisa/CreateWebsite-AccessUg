# Proca Student HTML App (Installable Chrome PWA)

Upload all files in this folder (`index.html`, `manifest.webmanifest`, `sw.js`, `pwa-192x192.png`, `pwa-512x512.png`, `pwa-maskable-512x512.png`, `apple-touch-icon.png`) to your GitHub repository with **GitHub Pages** enabled (either at the repo root or inside a subfolder like `/student/`).

## How to Install on Phone or Desktop
1. Open the GitHub Pages URL in **Google Chrome** (for example `https://yourusername.github.io/your-repo/`).
2. Tap the **Install Proca App** button inside the app, OR tap **Chrome Menu (⋮) → Install app / Add to Home screen** (on Desktop: **⋮ → Cast, save, and share → Install page as app...**).
3. Launch **Proca MDM** directly from your home screen or desktop as a standalone app!

## Note on Browser PWA vs. Native Android APK
- This HTML PWA runs inside Chrome and connects directly to your Supabase backend for **Device Enrollment, Student Login, Branding/Policy Sync, In-App Web Search Filtering, Remote Lock, and Activity Trace Logging**.
- Because browsers cannot call Android `DevicePolicyManager` APIs, use the native `proca-android-mdm.zip` APK (`app-release.apk`) when you need Android Device Owner / Managed Chrome OS restrictions on dedicated school tablets.
