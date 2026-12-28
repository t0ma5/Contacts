# Contacts

Minimalist contacts app for Android 11+ on phones with arm64. No internet permission, no Google Play services, no ads, no tracking.

**[Download the test version](https://github.com/t0ma5/Contacts/releases)**, about 3 MB. Open the APK on the phone to install it. Showing, importing, exporting and backing up contacts were tried on a real phone, the rest not yet. It changes the real contacts of your phone, so export them with your current app first.

![Three screens: the list of contacts, one contact with numbers, e-mail and address, and a search in the light theme](docs/pictures/screens.png)

<sub>Screens of the real app. The people are made up.</sub>

## What it does

- **List**: all contacts or only the favorites, with letters at the side to jump to. Sort by first or last name, dark and light.
- **Search** in names, nicknames, numbers, e-mails and companies.
- **Add and change**: photo, several numbers, e-mails and addresses, birthdays and other dates, websites, messengers, relations, a note.
- **Call and write**: a tap on a number opens your phone app with the number filled in. This app never calls by itself.
- **Groups**: create, rename and delete them, add and remove contacts. A group with one name in several accounts is shown as one.
- **Delete with undo**, and a **bin** that keeps deleted contacts for 30 days.
- **Hidden contacts** that only this app can see. Other apps, also your phone app, don't get them. Your fingerprint, your face or the PIN of the phone opens them.
- **Home screen**: an icon that opens a contact, or your phone app with one of its numbers filled in.
- **Import and export** of `.vcf` files. Before an import you see who is new and choose. Contacts that are here already are not added twice.
- **Clean up**: finds contacts with the same name, number or e-mail and joins them. Nothing is deleted, and "Undo" or later "Separate" takes it back. Also lists contacts without a number or without a name, and adds the country code to numbers that lack it: "040 123 4567" becomes "+358 40 1234567". You see each change before, and "Undo" takes it back.
- **QR code** of a contact, for the camera of another phone. You choose what is in it.
- **Share** one or several contacts, and only what you choose: the number without the address, for example. And open a `.vcf` from another app.
- **For other apps**: "Add to contacts" from the phone app, choosing a contact or a number, showing and changing one.
- **Automatic backup** once a day, if something changed, to a folder of your choice. The newest 10 files are kept.

## Good to know

- Contacts stay in Android's own list, so your phone and SMS apps see them too. Changing to this app or away from it loses nothing. What you delete here is gone there as well.
- If a contact is in a Google account, Google still syncs it. The page of a contact says where it is kept.
- Contacts of apps such as WhatsApp can only be read. What you add is saved beside them.
- A hidden contact leaves Android's list, and the account it was in. When somebody hidden calls, your phone shows only the number. If its icon is on the home screen, the icon loses the name and the photo.
- The lock of the hidden contacts needs a screen lock on your phone, and opens for everybody who can open that. After a minute outside the app it is locked again. It is a door in this app, not encryption, and it doesn't protect backups and exported files.
- Hidden contacts are only in this app. Removing the app deletes them, unless they are in a backup or an export. They are in both, unless you turn that off, and can be read there like all others. If you move to a new phone with Android's own transfer, it may take them along.
- The bin is only in this app too, and is not in backups. A restored contact is a new one for Android, so other apps such as WhatsApp may need a moment to find it again. Details that this app doesn't know, such as a ringtone, don't come back.
- Joined contacts are one on this phone. If both are in a Google account, contacts.google.com still shows two.
- The country code comes from the rules that Android has for each country. Emergency and other short numbers, and numbers that are not complete, stay as they are. Numbers of hidden contacts are not looked at.
- Exported files and backups are not encrypted. Everyone who has the file can read it.
- "Check for updates" in the settings opens the releases in your browser. The app itself never goes online.

The plan and the choices behind it are in [docs/PLAN.md](docs/PLAN.md).

## Build

Needs JDK 21 or newer and the Android SDK with platform 37.1.

```
./gradlew assembleDebug
```

GitHub runs the tests and builds a signed APK when code is pushed to `main`, see [android.yml](.github/workflows/android.yml).
Before a release it also presses through the real app on emulators with Android 11 and 16, see [phone.yml](.github/workflows/phone.yml).

## Licence

[AGPL-3.0](LICENSE). Work of others in it keeps its own licence. The full list is in the app: Settings, Licences. Among it:

- Parts of the import and export, [GPL-3.0](docs/GPL-3.0.txt)
- ez-vcard and vinnie, BSD and MIT, and ZXing, Apache-2.0
- The font Montserrat, [SIL Open Font License](docs/OFL.txt), and the mark of GitHub from Octicons, MIT
