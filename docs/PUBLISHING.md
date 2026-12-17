# Publishing the shareable version

One-time setup for the person who releases the app. People who install it don't do any of this.

## 1. Create the signing key

Every release must be signed with the same key. **If it's lost, nobody can update their copy, so keep a backup of the file and its password somewhere safe.** Never commit it: this repository is public.

In PowerShell, in a folder outside this repository (you'll be asked to choose a password):

```powershell
& "C:\Program Files\Android\Android Studio\jbr\bin\keytool.exe" -genkeypair -v -keystore plantcare-release.keystore -storetype PKCS12 -alias plantcare -keyalg RSA -keysize 2048 -validity 10000
```

Show its SHA-1, needed in step 3:

```powershell
& "C:\Program Files\Android\Android Studio\jbr\bin\keytool.exe" -list -v -keystore plantcare-release.keystore -alias plantcare
```

## 2. Let GitHub sign releases

Copy the key as text:

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("$PWD\plantcare-release.keystore")) | Set-Clipboard
```

In the repository, open **Settings > Secrets and variables > Actions** and add:

| Secret | Value |
|---|---|
| `SHAREABLE_KEYSTORE_BASE64` | the copied text |
| `SHAREABLE_KEYSTORE_PASSWORD` | the password you chose |

Each push to `shareable` then publishes a release named `shareable-v1.0.N`. Without the secrets the build still runs, and the APK is under that run's **Artifacts**, signed with a temporary key. Don't share that one: later releases can't update it.

The build refuses to publish unless the key's SHA-1 matches `EXPECTED_SHA1` in `.github/workflows/shareable.yml`, which is the SHA-1 registered with Google. If you ever start over with a new key, change both.

## 3. Turn on Google backup

1. At <https://console.cloud.google.com>, create a **new project** used only for this app. Don't turn on billing.
2. In **APIs & Services > Library**, enable **Google Drive API** and **Google Sheets API**.
3. In **Google Auth Platform**, set the app name, your support email, and **External** audience.
4. In **Data access**, add only `https://www.googleapis.com/auth/drive.file`. Google classes it as non-sensitive, so the app doesn't need Google's review. Adding a wider permission would change that.
5. In **Clients**, create an **Android** client with package name `io.github.andrewbartelsmeyer.plantcare` and the SHA-1 from step 1.
6. To try a copy built in Android Studio, add a second Android client with the same package name and your debug key's SHA-1.
7. In **Audience**, choose **Publish app**. Until then only test users you list can connect.

The app has no client ID in its code: Google recognises it by package name and signing key. To show a logo on the sign-in screen, Google requires its lighter "brand verification".

## Before sharing widely

- **Android developer verification.** Google is extending this worldwide in 2027. Unregistered apps will take extra steps to install. A free limited account covers up to 50 devices: <https://developer.android.com/developer-verification>.
- **Gemini's terms** require users to be 18 or over, describe the API as for professional rather than consumer use, and call for paid service in the EU, UK and Switzerland. Read them before promoting the Gemini option: <https://ai.google.dev/gemini-api/terms>.
- **Licence.** The repository has none, so others have no clear right to reuse the code.
