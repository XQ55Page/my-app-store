# Rules

- README.md: one very short, simple description of the app only. No instructions, no explanations, no talking to the owner.
- App names are always in English, and always start with XQ55, never XQ (README title, store listing, release titles).
- Write app names in full, as in the README title. Only the launcher label on the device is shortened, and it starts with XQ (for example XQ Browser).
- Every app supports Arabic and English, and light and dark themes.
- Always reply to the owner in Arabic.
- Icons: the original XQ55 head, unchanged, in black on the gold gradient, with a body that shows what the app does.
- After publishing an update, also send the owner the APK file in the conversation. Every APK sent to the owner has its version in the file name (for example xq55-mybox-1.0.19.apk), and the message names the app and its version.
- When the owner says «حدّث المتجر»: run the `sync-apps.yml` workflow (workflow_dispatch) in this repo, wait for it to finish, then report which apps got a new version and send their APK files. The 15-minute schedule does not fire on its own for now.
