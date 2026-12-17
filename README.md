# Plant Care

An Android app for a plant-care Google Sheet. The sheet stays the source of truth: the app reads from it and writes to it directly, so changes made in either place show up in the other.

## Features

- **Sort** by watering urgency (days past due, negative = not due yet), by room (grouped), or by fertilizer need. In room view, the ⇅ button lets you put the rooms in your own order; that order (and your chosen sort) is saved on the phone only, not in the sheet.
- **One-tap "Watered" / "Fertilized"** buttons set the last-watered / last-fertilized date to today, with Undo.
- **Plant details and editing.** Tap a plant to open its photo and full details in a pop-up over the blurred list; close it (✕, Back, or tap outside) and you are back where you were in the list. Tap the pencil icon to edit any field, including picking any past date for last watered or last fertilized.
- **Photos.** Take a photo or pick one from your gallery on a plant's detail screen. It's saved to a "Plant Care Photos" folder in your Google Drive, and its link goes in a "Photo" column in the sheet (added automatically the first time). The list shows a small thumbnail next to each plant that has a photo; tap the plant to see it full size.
- **Add plants** with care values suggested by Claude (Claude Haiku 5.5, for speed) after you type the plant's name. The suggestions follow the style of your existing rows, and they never overwrite a field you've typed in.
- **Copy care from another plant.** In Add and Edit, **Copy care from…** fills in another plant's watering and/or fertilizing instructions and intervals (never names, dates or photos). While adding, typing a name you already have (e.g. "pothos") offers to copy that plant's care. On a plant's details, **New plant like this** opens Add with its room and care filled in.
- **Two-way sync.** The app reloads the sheet when it opens, every 60 seconds while it's on screen, and when you pull down to refresh. Every button press writes to the sheet straight away. Before each write the app checks that the row still holds the same plant, so sorting or inserting rows in Sheets won't make it update the wrong plant.

## How the sheet is read

Columns are found by their header text, so you can reorder them:

| Header (row 1) | Used for |
|---|---|
| `Plant` | Name (required) |
| `Room` | Room sort and grouping |
| `Last watered` | Watering urgency; set by the Watered button |
| `Days since water` | Not read. New rows get `=DAYS(NOW(),C<row>)` to match your existing rows |
| `Water instructions` | Shown in the plant card's details |
| `Water interval` | Days between waterings. Overdue = days since watered − interval |
| `Fertilizer instructions` | Shown in the details; also used to estimate fertilizer timing |
| `Last fertilized` | Set by the Fertilized button |
| `Fertilizer interval` *(optional)* | Exact days between feedings |
| `Photo` *(added by the app)* | Google Drive link to the plant's photo |

**Fertilizer need.** Your sheet has no fertilizer interval column right now, so the app estimates one from the instructions text ("Monthly" = 30 days, "Every 1–2 months" = 30, "Once in spring + once in summer" = 90). It also reads the growing season: in December, "spring & summer only" or "May–September" plants show as *off-season* and sort to the bottom. Estimated values are marked "(est.)". For exact control, tap **Settings → Add "Fertilizer interval" column**. That adds the header in the first empty column; then fill in day counts in Sheets.

## Setup

### 1. Google Cloud (one time, about 10 minutes)

The app signs in with your Google account to read and write the sheet. Google requires an OAuth client for this:

1. Go to <https://console.cloud.google.com/> and create a project (e.g. "Plant Care").
2. **APIs & Services → Library** → enable **Google Sheets API** and **Google Drive API** (for photos).
3. **APIs & Services → OAuth consent screen**: choose *External*, fill in the app name and your email. Leave it in *Testing* and add your Google account under **Test users**.
4. **APIs & Services → Credentials → Create credentials → OAuth client ID** → type **Android**:
   - Package name: `app.plantcare`
   - SHA-1 certificate fingerprint: the fingerprint of the key that signs your APK. For Android Studio debug builds on Windows:
     ```powershell
     keytool -list -v -keystore "$env:USERPROFILE\.android\debug.keystore" -alias androiddebugkey -storepass android -keypass android
     ```
     (`keytool` ships with Android Studio's JDK under `jbr\bin`.)

You don't need to copy a client ID into the app. Google matches the app by its package name and signing key.

### 2. AI key for suggestions (optional): Claude or Gemini

In the app's Settings, choose **Claude** or **Gemini** under "AI suggestions" and paste that provider's key. Keys are stored only on your phone, in app-private storage. The app works without a key; you just won't get suggestions.

- **Claude:** create a key at <https://platform.claude.com/> → **API keys** (needs prepaid credit; about $0.0002 per suggestion). Uses Claude Haiku 5.5.
- **Gemini:** create a key at <https://aistudio.google.com/apikey> → **Create API key**, in your Plant Care Cloud project (import the project into AI Studio first if it isn't listed). Since May 2026 these are "authorization keys" tied to a service account; they're limited to the Gemini API, and Google no longer lets them be restricted to an Android app or website (only to IP addresses, which doesn't suit a phone). Keep billing off that project so the key can't cost money, and use **Rotate key** in Google Cloud → Credentials if it ever leaks. A new key can take a minute to start working. The model defaults to `gemini-flash-latest`, which tracks Google's current Flash model; you can change it in Settings. The same key works in the Android app and the web app.

### 3. Build and install

1. Install [Android Studio](https://developer.android.com/studio) and open this folder.
2. Enable developer mode and USB debugging on your phone, plug it in, and press **Run**.

### Installing updates without a cable

Every push to `main` is built by GitHub Actions. Once the `DEBUG_KEYSTORE_BASE64` repository secret holds your debug keystore, each build is also published on the repository's **Releases** page as `plant-care-1.0.N.apk`, signed with your key, so Google sign-in works and it installs over your current copy. On the phone, open the Releases page, tap the newest APK, and install it (Samsung: turn Auto Blocker off first).

To add the secret, copy the keystore as base64 in PowerShell:

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("$env:USERPROFILE\.android\debug.keystore")) | Set-Clipboard
```

Then go to GitHub → the repository → **Settings → Secrets and variables → Actions → New repository secret**, name it `DEBUG_KEYSTORE_BASE64`, and paste.

The version number is the commit count, so builds from Android Studio and from GitHub always install over older ones.

### 4. First run

On the Settings screen:
- **Spreadsheet URL or ID**: paste the sheet's URL.
- **Tab name**: `Plants`
- **Anthropic API key**: optional.

Tap Save, pick your Google account, and allow Sheets access.

## Web app (iPad, or any browser)

The `web/` folder is the same app as a web page, laid out for iPad: the plant list on the left and the open plant on the right (on a phone-width screen, details pop up over the blurred list). It uses the same sheet, the same Drive photos, and the same Claude or Gemini suggestions, and needs no Apple account. GitHub Pages publishes it on every push that changes `web/`, at `https://<your-github-user>.github.io/plant-care-app/`.

One-time setup:

1. **Turn on GitHub Pages:** repository **Settings → Pages → Source: GitHub Actions**. Then **Actions → Publish web app → Run workflow**.
2. **Add a web sign-in client** in the same Google Cloud project: **APIs & Services → Credentials → Create credentials → OAuth client ID → Web application**.
   - Authorized JavaScript origins: `https://<your-github-user>.github.io`
   - Authorized redirect URIs: `https://<your-github-user>.github.io/plant-care-app/` (with the trailing slash)
3. On the iPad, open the page in Safari, tap **Share → Add to Home Screen**, and open it from the new icon.
4. In the app's **Settings**, paste the web client ID, the spreadsheet URL, and an AI key if you want suggestions. Everything is stored in that browser only.

Notes:

- Google gives web pages a one-hour sign-in. When it runs out, the app quietly reconnects the next time you open it; if Google needs you to confirm, tap **Reconnect**.
- The same Gemini key works here as on Android (Google no longer offers app or website restrictions for Gemini keys).
- Open the page with `?demo` to try it with sample plants and no Google account.
- The web app is plain HTML, CSS and JavaScript with no build step; to try changes locally, serve the `web/` folder with any static web server.

## Project layout

```
app/src/main/java/app/plantcare/
  Plant.kt            data model, watering/fertilizer urgency, schedule estimation
  SheetsRepository.kt Sheets REST API v4: read, write a date, add a row, header mapping
  GoogleAuth.kt       OAuth access token via Google Identity Services AuthorizationClient
  CareSuggester.kt    shared suggestion prompt and reply parsing
  ClaudeSuggester.kt  Claude Haiku 5.5 call (Anthropic Java SDK) for new-plant suggestions
  GeminiSuggester.kt  Gemini call (REST API) for new-plant suggestions
  DrivePhotos.kt      photo upload/download in Google Drive (drive.file scope)
  PlantViewModel.kt   state, sorting, auto-refresh, optimistic updates with undo
  ui/                 Compose screens: list, add plant, settings
```
