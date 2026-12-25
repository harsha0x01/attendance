# NRCM Attendance

A clean attendance app for NRCM (Narsimha Reddy Engineering College) students.
The app UI is a single static web page; the Android app is a thin WebView shell
that loads it from **GitHub Pages** and talks to the college portal itself —
**no backend server needed**.

## How it works

```
git push ──► GitHub Pages (index.html)  ◄── WebView APK opens this URL
                                   │
             UI calls /api/* ──────┘  (same code in browser and app)
                                   │
   in the APK these calls are answered natively by the app,
   which talks to www.nrcmec.org itself (PortalClient/PortalParser)
```

- **UI change → push to GitHub → the app updates itself** (no new APK)
- Portal-website change (rare) → update `android/.../PortalParser.kt` → new APK
- In a plain browser with no backend the app simply shows **"Server unreachable"** —
  it never shows fake data.

## Repo layout

```
index.html          the whole app UI (one file: HTML + CSS + JS)
dev-server/         OPTIONAL local server for testing the UI in a desktop browser
android/            WebView shell (Kotlin) that loads the site + answers /api/*
```

## Publish the UI (Vercel)

1. Create a GitHub repository and push this project:
   `git init && git add . && git commit -m "nrcm attendance" && git branch -M main`
   then `git remote add origin <repo-url> && git push -u origin main`
   (or upload the files via the GitHub website — see the guide in the release notes).
2. Go to [vercel.com](https://vercel.com) → **Sign up with GitHub**.
3. **Add New → Project** → **Import** your repository (grant Vercel access if asked).
4. In the settings screen: Framework Preset **Other**, leave **Build Command** and
   **Output Directory** empty → click **Deploy**.
5. Your live URL is `https://<project-name>.vercel.app` — every future push to GitHub
   redeploys it automatically. That URL is what the Android app loads.

## Build the Android app

1. Open `android/` in Android Studio (or run `./gradlew assembleDebug`).
2. Before building, set your Pages URL in
   `android/app/src/main/java/com/nrcm/attendance/MainActivity.kt`
   (`SITE_URL` constant).
3. Install the APK. The app opens your live site; saved passwords work through
   Android autofill; the back button works like a normal app.

## Testing the UI locally (optional)

```
cd dev-server
python3 server.py        # then open http://localhost:8080
```

Log in with your real roll number and password — data is fetched live from the
portal and never stored.

## Privacy

- The password is sent to the college portal only, over HTTPS, and is **never
  stored** (not in the app, not in the site, not in the repo).
- Only your roll number is remembered (localStorage / app preferences).
- Attendance data is fetched only when you log in or tap refresh.
