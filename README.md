# PROCA Student Launcher — Native Android

A Kotlin + Jetpack Compose Android HOME launcher integrated with the existing PROCA Supabase project.

## What is implemented

- Registers `MainActivity` as both a normal app and an Android HOME/DEFAULT launcher.
- Requests the Android Home role after successful device enrollment on Android 10+.
- Discovers installed apps that expose a `MAIN` + `LAUNCHER` activity using `PackageManager` and Android package-visibility `<queries>`.
- Displays each installed app's real Android label and icon; launches the app's native launcher activity.
- Provides a first-screen quick-launch row and a scrollable three-column application library, with a search field and bottom dock.
- Enrolls a device through the existing `enroll-device` Edge Function using a P-256 ECDSA key held in Android Keystore (StrongBox attempted where supported).
- Obtains short-lived device access JWTs through the existing `device-token` challenge/exchange flow.
- Signs in students through Supabase Auth password grant, checks the active `memberships` row for `role = student` and the enrolled `school_id`, and loads the student's profile.
- Persists Supabase refresh/access tokens in encrypted Android preferences; refreshes expired sessions and verifies membership on restore.
- Loads school branding and the active school-wide app policy using the device-scoped token. The launcher fails closed (shows no apps) until it has loaded an active policy.
- Logs out the Supabase local session and clears stored user tokens.

## Project settings

- Package/application ID: `com.proca.studentlauncher`
- Namespace: `com.proca.launcher`
- Minimum Android: 8.0 / API 26
- Compile/target SDK: 35
- JDK: 17
- Android Gradle Plugin: 8.7.3 / Gradle 8.9

The Supabase URL and publishable key are copied from the existing PROCA PWA source supplied in this conversation. The publishable key is intended for client use; never put a service-role key in this app.

## Build in Android Studio

1. Install Android Studio with Android SDK Platform 35 and JDK 17.
2. Open this `proca-native-launcher` folder as an existing Gradle project.
3. From the project folder, run `./gradlew assembleDebug` (Windows: `gradlew.bat assembleDebug`). The included bootstrap script downloads Gradle 8.9 if needed; Android Gradle Plugin and dependencies are then resolved by Gradle.
4. Build > Build Bundle(s) / APK(s) > Build APK(s).
5. Install the debug APK on a test Android phone.
6. Enroll using a valid PROCA school enrollment token.
7. Accept the system prompt to set PROCA as the default Home app. If it does not appear, open Android Settings > Apps > Default apps > Home app and select PROCA Launcher.
8. Sign in with a Supabase account that has an active student membership in the enrolled school.

## Backend expectations

This client uses the deployed function contracts that were inspected in the existing project:

- `POST /functions/v1/enroll-device`
- `POST /functions/v1/device-token` (`challenge`, then `exchange`)
- Supabase Auth `/auth/v1/token?grant_type=password`, `/auth/v1/token?grant_type=refresh_token`, `/auth/v1/user`, and `/auth/v1/logout`
- RLS-protected `memberships`, `profiles`, `school_branding`, and `app_policies` REST endpoints

The active policy must be a school-wide policy, matching the existing `publish-policy` Edge Function behavior. Only apps visible to Android's launcher-intent package query are listed; Android itself controls package visibility and installed app availability.

## Important scope limits

This is the native launcher component, not a complete Android Enterprise Device Owner agent. It does not yet enforce kiosk/lock-task mode, prevent Settings or another launcher from being selected, process remote lock/wipe commands, or install/uninstall apps. Those require a separately provisioned Device Owner/DPC component and corresponding tested backend command handlers. Hiding an app in this launcher is not equivalent to OS-level app blocking.

The project source is prepared here, but no APK has been compiled or tested on a physical Android device in this environment because the Android SDK and Gradle executable are not installed. The first Android Studio build and real-device enrollment/login test remain required before production deployment.
