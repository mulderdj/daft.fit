# Capacitor 8 Mobile Wrapper & OS Share-Sheet Guide (Milestone 1.5 — Track B)

This repository runs both as a zero-install **web PWA** and as a native **Android / iOS Capacitor 8** wrapper with CORS-free native HTTP (`CapacitorHttp`) and direct OS Share-Sheet `.fit` ingestion (`@capgo/capacitor-share-target`).

## 1. Install Dependencies & Build Web Bundle
```bash
npm install
npm run typecheck
npm test
npm run build
```

## 2. Add Android Platform (Linux / macOS / Windows)
```bash
npx cap add android
npx cap sync android
```

### Wire Android `.fit` Share-Sheet Intent Filter
1. Open `android/app/src/main/AndroidManifest.xml`.
2. Ensure `<activity android:name=".MainActivity">` sets `android:launchMode="singleTask"`.
3. Paste the `<intent-filter>` blocks from `mobile/android-intent-filter.snippet.xml` inside `<activity>`.
4. Rebuild and launch in Android Studio:
   ```bash
   npm run cap:android
   ```

Now, from Garmin Connect, Wahoo ELEMNT, Hammerhead, or the Android Files app, tapping **Share -> Activity Feed** on a `.fit` export opens the **Import `.FIT`** screen directly with your local privacy-zone redaction preview ready to confirm.

## 3. Add iOS Platform (macOS + Xcode)
```bash
npx cap add ios
npx cap sync ios
npm run cap:ios
```

### Wire iOS Share Extension
1. In Xcode, choose **File -> New -> Target -> Share Extension** (`ShareExtension`).
2. Add the same App Group (`group.org.decentralized.activityfeed`) under **Signing & Capabilities** to both the **App** target and **ShareExtension** target (matching `capacitor.config.ts`).
3. Add URL Scheme `activityfeed` under **App -> Info -> URL Types**.
4. Replace `ShareExtension/ShareViewController.swift` with `mobile/ios-ShareViewController.swift`.

## 4. Networking & TLS Notes
- Both Android and iOS block cleartext `ws://` and `http://` by default outside local development. Point mobile builds at your HTTPS/WSS pilot endpoints (`deploy/pilot/` behind Caddy TLS).
- On native builds, `selectPlatformFetch()` automatically routes `BlossomBlobStore` uploads (`PUT /upload`) and downloads (`GET /{sha256}`) through `CapacitorHttp`, bypassing WebView CORS restrictions while verifying `SHA-256` locally on the exact returned bytes.
