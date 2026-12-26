# Plan

Contacts (`contacts.app`) is a new contacts app for Android 11 and up, arm64. It has the look of Gallery and NoteSync, and takes
[Fossify Contacts](https://github.com/FossifyOrg/Contacts) 1.6.0 as its guide for what a contacts app must do. English only, dark by
default. No internet permission, no Google Play services, no ads, no tracking.

A step is done when its tests are green. Nothing is built, locally or on GitHub, before the owner says so.

**26 December 2026:** the code and the tests for steps 1, 2, 3 and 5 are written, but nothing has been compiled or run yet. Step 4 waits
(owner, 26 December 2026). Steps 6 to 8 are open.

## Decided by the owner, 26 December 2026

- Contacts are kept in Android's own list, so the phone app, SMS and other apps see them. No hidden second list.
- A new app in Kotlin and Compose. Not a fork.
- In the first version, besides the basics: groups, automatic backup, duplicates, QR code.
- A tap on a number opens the phone app with the number filled in. No permission to make calls.

## Steps

1. **Start**: project, look, access to contacts, list with letters and fast scrolling, search, one contact, light theme.
2. **Change**: add, edit, photo, favorites, select several, delete with undo.
3. **Files**: import and export `.vcf`, share, open a `.vcf` from another app.
4. **Groups**: create, rename, delete, add and remove contacts.
5. **Backup**: a `.vcf` in a folder of your choice, by itself.
6. **Duplicates and QR code.**
7. **Other apps**: choose a contact for another app, "Add to contacts" from the phone app, edit from outside.
8. **Release**: icon, README with pictures, GitHub workflow with the check that the app can't go online, first APK.

After step 3 it can replace a contacts app for daily use. It should be tried on a real phone then, not at the end.

## Pages

| Page | What is there |
|---|---|
| Contacts | Title row with search, plus and menu. Tabs: All and Favorites, later Groups. Rows: small square photo or first letter, name. No number in the row by default |
| One contact | Photo if there is one, name, then numbers, e-mails, addresses, dates, websites, note. Tap a number: phone app. Icon beside it: message. Long press: copy. At the top favorite, edit, menu (share, QR code, groups, delete) |
| Edit | Name and number first. "Add field" opens a menu with the rest, so an empty form has two or three fields, not fifteen. What was typed stays if the app is closed |
| Group | The contacts in it, "Add contacts", menu with rename and delete |
| Duplicates | Pairs with the same number, e-mail or name, "Join" for each, "Not the same" to hide it |
| Settings | Sort by first or last name, show name as first-last or last-first, numbers in the list, light theme, backup, new contacts go to, import, export, licences, source |

Main menu: Select, Import, Export, Settings, later Duplicates.

## How the hard parts work

**Where new contacts go.** This is the main risk of the plan. From Android 16 on, apps made for Android 16 or later may not save a
contact on the phone only while the phone's default for new contacts is a Google (or other online) account. Android then answers
with an error (`RESTRICT_CONTACTS_CREATION_IN_ACCOUNTS` in its contacts provider, on phones that have the rule switched on). So:

- The default is the phone itself (`RawContacts.getLocalAccountName`).
- Before saving, the app asks Android for the default (`DefaultAccount.getDefaultAccountForNewContacts`, Android 16 and up).
- If it is an online account, the app says so in a notice: "New contacts are saved in your Google account", with the button "Change",
  which opens Android's own page for it (`Settings.ACTION_SET_DEFAULT_ACCOUNT`). It never does this silently.
- A save that fails keeps the form open with everything typed in it.

**Offline** means that this app can't go online. If a contact is in a Google account, Google still syncs it. The contact page says
where a contact is kept.

**Editing** writes only the fields that were changed, each in the entry it came from, in one batch. Fields the app doesn't know, such as
those of WhatsApp, are never touched. Before writing it checks that nobody else changed the contact meanwhile.

**Delete with undo.** Android has no bin for contacts. The contact disappears from the list at once and is deleted when the 5 seconds are
over or the app is left. If the app is stopped before that, the contact is still there: the mistake is on the safe side.
Deleting and adding again would be simpler, but links to other apps would be lost.

**Joining duplicates** uses Android's own link between entries (`AggregationExceptions`). Nothing is deleted, and "Separate" takes it back.
The catch: contacts.google.com still shows two if both are in the Google account.

**vCard** with ez-vcard, and the import and export of Fossify as the base. Written as version 3.0, because more apps read it than 4.0.
Fields the app can't keep are counted and told after the import, never dropped silently. The same file imported twice doesn't
make everything double. Fixes that wait in Fossify and belong in from the start:

| Fossify | What |
|---|---|
| [PR 497](https://github.com/FossifyOrg/Contacts/pull/497) | Names from files that only have the full name |
| [PR 574](https://github.com/FossifyOrg/Contacts/pull/574) | Spaces around names that break the sorting |
| [PR 543](https://github.com/FossifyOrg/Contacts/pull/543) | Own labels of messengers with a space break the export |
| [PR 555](https://github.com/FossifyOrg/Contacts/pull/555) | The list follows changes made by other apps |

**Backup** once a day if something changed, with Android's `JobScheduler` (WorkManager would bring a network permission along). The newest
10 files are kept. A new file is complete before an old one is removed. If the folder is gone, a notice says so. The file is not
encrypted: "Everyone who has the file can read it."

**Groups** have no pages before step 4, but they are not lost: the contact page names them, and export, backup and import keep them.

**QR code** holds name, numbers, e-mails and address, without photo and note, as a code gets unreadable otherwise.

## Technology

- The versions of Gallery: Kotlin 2.5.0, AGP 9.5.3, Compose BOM 2026.12.00, `minSdk` 30, `targetSdk` 37, one module, no Hilt, no Room.
  Android's list is the database, settings are in a small file.
- Added: ez-vcard (without its parts for JSON and HTML), ZXing core for the QR code. No image library: contact photos are small.
- No native code, so the APK runs on arm64 without being split.
- Permissions: read and write contacts, start after a reboot (for the backup). Nothing else.
- `ui/` comes from the design skill. `data/` has one file each for reading, changing, vCard, backup and duplicates.
- Tests with Robolectric and a pretend contact list, screenshots in dark and light, at normal and largest font, 360 dp wide.
  Must hold: 5,000 contacts scroll smoothly, a contact survives export and import unchanged.
- What Robolectric can't show: the rule of Android 16 above, and what Google or Samsung do to contacts. That needs a real phone.

## Features of Fossify Contacts

| Feature | Here |
|---|---|
| List, search, sorting, favorites, groups, all fields | yes |
| Import, export, automatic backup | yes |
| Hidden contacts only for Fossify apps | no, by decision |
| Calling directly, call confirmation, dialpad button | no, the phone app does it |
| Colors, icon colors, font size, start tab, which tabs and fields are shown | no. Font size follows Android, fields without content are not shown |
| Merging duplicates in the list only | replaced by real joining |
| Languages | English first, all texts are in `strings.xml` |
| SIM contacts | later, only if needed |
| Bin that keeps deleted contacts for 30 days | later |

## Licence

AGPL-3.0 like Gallery and NoteSync. The parts from Fossify stay GPL-3.0 and are named, with its text in `docs/`. Montserrat: OFL.
ez-vcard: BSD. ZXing: Apache-2.0.
