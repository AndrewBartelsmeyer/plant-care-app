# Plant Care (shareable version)

An Android app for keeping track of watering and fertilizing. Plants and photos are stored on your phone. No account is needed, and it works offline.

**To install it on your phone, see [INSTALL.md](INSTALL.md).**

This is the `shareable` branch. The [`main`](../../tree/main) branch holds the personal version, which reads and writes a Google Sheet directly.

## Features

- **Sort** by watering urgency, by room (in an order you choose), or by fertilizer need.
- **One-tap Watered and Fertilized**, with Undo.
- **Add, edit and delete plants**, with a photo for each and pot details.
- **Copy care** from another plant, or start a new plant from an existing one.
- **Backup files.** Save everything to a .zip and restore it on any phone.
- **Import a spreadsheet** saved as CSV.
- **Optional Google backup.** Keeps a copy in your own Google Drive (a spreadsheet plus photos), updated automatically. The app can see only files it created.
- **Optional AI suggestions** for a new plant's care, using your own Gemini or Claude key.

Tap the **?** icons in Settings for step-by-step guides.

## Privacy

- Plants, photos and settings stay on the phone unless you save a backup file or turn on Google backup. There are no ads, analytics or servers of ours.
- Android's own phone backup, if you have it on, includes the plant list but not photos or API keys.
- Asking for an AI suggestion sends the new plant's name, room, pot details and photo (if you added one), and the care details of up to four of your plants, to the provider you chose. Photos of your other plants are never sent.
- API keys are encrypted on the phone and never included in backups.

## How it fits together

```
app/src/main/java/app/plantcare/
  Plant.kt            The plant model and its watering and fertilizing schedule
  PlantDatabase.kt    On-phone storage (Room): the source of truth
  PhotoStore.kt       Photos as files in private storage
  BackupFile.kt       .zip backup files
  PlantTable.kt       CSV import and export, and spreadsheet rows
  GoogleBackup.kt     One-way backup to Drive and Sheets, and restore
  BackupManager.kt    Backup settings and the automatic background backup
  SecretStore.kt      Encrypts API keys with Android's Keystore
  *Suggester.kt       Gemini and Claude care suggestions
  ui/Guides.kt        The in-app how-to guides
```

Changing a plant's stored fields needs a database migration: see `PlantDatabase.kt`.

## Building

Open in Android Studio, or with JDK 17 and Gradle 8.11.1:

```
gradle testDebugUnitTest assembleDebug
```

Google backup needs a one-time setup by whoever publishes the app: see [docs/PUBLISHING.md](docs/PUBLISHING.md). Everything else works without it.
