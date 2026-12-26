# Contacts

Minimalist contacts app for Android 11+ on phones with arm64. No internet permission, no Google Play services, no ads, no tracking.

**[Download the test version](https://github.com/t0ma5/Contacts/releases)**, about 3 MB. Open the APK on the phone to install it. Most of it has not been tried on a real phone yet, and it changes the real contacts of your phone, so export them with your current app first.

![Three screens: the list of contacts, one contact with numbers, e-mail and address, and a search in the light theme](docs/pictures/screens.png)

<sub>Screens of the real app. The people are made up.</sub>

## What it does

- **List**: all contacts or only the favorites, with letters at the side to jump to. Sort by first or last name, dark and light.
- **Search** in names, nicknames, numbers, e-mails and companies.
- **Add and change**: photo, several numbers, e-mails and addresses, birthdays and other dates, websites, messengers, relations, a note.
- **Call and write**: a tap on a number opens your phone app with the number filled in. This app never calls by itself.
- **Delete with undo** for 5 seconds. After that a contact is gone for good.
- **Import and export** of `.vcf` files. Contacts that are here already are not added twice, and what can't be kept is told before the import.
- **Share** one or several contacts, and open a `.vcf` from another app.
- **Automatic backup** once a day, if something changed, to a folder of your choice. The newest 10 files are kept.

## Good to know

- Contacts stay in Android's own list, so your phone and SMS apps see them too. Changing to this app or away from it loses nothing. What you delete here is gone there as well.
- If a contact is in a Google account, Google still syncs it. The page of a contact says where it is kept.
- Contacts of apps such as WhatsApp can only be read. What you add is saved beside them.
- Exported files and backups are not encrypted. Everyone who has the file can read it.
- "Check for updates" in the settings opens the releases in your browser. The app itself never goes online.

## Not there yet

- Pages for groups. Groups are shown on the page of a contact, and kept in exports and backups.
- Joining duplicates, and QR codes.
- "Add to contacts" from other apps.

The plan and the choices behind it are in [docs/PLAN.md](docs/PLAN.md).

## Build

Needs JDK 21 or newer and the Android SDK with platform 37.1.

```
./gradlew assembleDebug
```

GitHub runs the tests and builds a signed APK when code is pushed to `main`, see [android.yml](.github/workflows/android.yml).

## Licence

[AGPL-3.0](LICENSE). Work of others in it keeps its own licence. The full list is in the app: Settings, Licences. Among it:

- Parts of the import and export, [GPL-3.0](docs/GPL-3.0.txt)
- ez-vcard and vinnie, BSD and MIT
- The font Montserrat, [SIL Open Font License](docs/OFL.txt), and the mark of GitHub from Octicons, MIT
