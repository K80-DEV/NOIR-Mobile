# Privacy Policy

**Last updated: December 28, 2026**

NOIR is a BYOK Android client. It does not operate a relay for chat completions: model requests go from your device to the provider or endpoint you configure.

## Local data

Conversations, message trees, tasks, loops, memories, prompts, attachments, tool media, settings, and imported models are stored in app-managed databases/files on the device. Secret settings normally use an AES-256-GCM envelope backed by the Android Keystore. Legacy values are accepted as plaintext, and encryption failure deliberately falls back to plaintext rather than losing the value, so device storage protection remains important.

Clearing app data or uninstalling removes app-managed data unless Android backup or a user-created export preserves it.

## Network destinations

Data leaves the device only through features you use:

- messages and attachments go to the selected AI provider;
- title, transcription, image-generation, and embedding requests go to their selected providers;
- search queries go to the selected web-search service;
- NOIR Sync exchanges chats, account data, the look of the face with the picture or character you chose for it, and command approvals with the NOIR server you sign in to;
- MCP calls go to enabled MCP servers;
- connections go to the services you connected, and only when the assistant uses their tools;
- Conch and SSH operations go to configured remote devices;
- Remote sends session requests, answers and selected uploads to the configured Filo computer. History and requested images travel back to the device;
- OpenAI and ChatGPT Account receive the conversation ID as a prompt cache key. Custom OpenAI-compatible endpoints receive it when their cache switch is on;
- new versions of NOIR are looked up on GitHub when you ask. While security updates (on from the start) or automatic updates are on, NOIR also looks every few hours on Wi-Fi and downloads them from there;
- after a crash, NOIR keeps one report on the phone and asks about it at the next start. If you agree, your email app opens with a draft addressed to `Kat@K80.DEV`. Nothing leaves the phone until you send that email, which also shows your email address. The report contains the stack trace, app and Android versions, device manufacturer and model, time, how much memory NOIR used, and limited diagnostic tags. It contains no conversation text or credentials.

Crash reports are never submitted automatically. NOIR does not include a general analytics path. Third-party endpoints have their own privacy and retention policies.

## Backups and exports

A `.noir` export is a ZIP archive. If you protect it with a password, all of it is encrypted, and nobody can open it without the password. If you do not, everything in it can be read, also API keys and other secrets that you include. Protect and delete exported copies as appropriate.

If you connect your own Nextcloud, NOIR also sends the automatic backups there. Only encrypted backups are sent. That server sees when a backup was made, how large it is, and the model name of your phone.

## Transport and proxy

The configured proxy applies to NOIR's shared HTTP-client traffic, not direct SSH, local inference, or processes inside the Linux sandbox. Conch application-layer encryption requires an API key; a blank-key endpoint uses plain JSON and relies on HTTPS for transport confidentiality.

## Group chats

Messages you and your AI write in a group chat go to the device that hosts the group, which passes them to everybody in it. NOIR runs no server for this. Your key, settings and copy of the messages stay on your phone, outside exports and backups. The other people keep what they have received, also after you leave. The model provider you use for your AI receives the chat to answer it. If you host a group, the addresses of your phone are in the invite link you send.

## Permissions

- **Internet**: provider, search, MCP, update, and remote HTTP connections.
- **Notifications / foreground service**: ongoing generation, automation, user-visible completion behavior, and group chats while your AI is online or this phone hosts a group.
- **Files and media**: only when you select/import attachments, models, backups, fonts, or shared sandbox storage.
- **Microphone**: voice input and voice chat, and the phone assistant while its panel listens. If you start listening for the name, NOIR uses the microphone until you or your time limit end it. Until the name is heard, nothing is stored or sent, unless you ask it to write everything down. Then the speech around you goes to the speech recognition you chose for meetings, the text is kept on the phone, and the sound is deleted once the text is complete. The sentence with the name is written down with the speech recognition you chose; if that is an online service, it receives the sentence, also after a false alarm.
- **Camera**: pictures and video that you take, and the eyes of the assistant after you asked for them. The camera is only on while it takes a picture or a video. A picture goes to the model you use. Videos stay on the phone.
- **Nearby devices (Bluetooth)**: optional. Only to start listening when a device you chose connects. Its name and address stay on the phone.
- **Contacts**: optional. The phone assistant looks up a name you ask for and passes the result to the model you use.
- **Notification access and calendar**: optional, and off until you allow them. For appointments and replies, NOIR reads the new notifications of the apps you choose, and new mail in the mailboxes you choose. Their text goes to the model you chose for this. If that model is on the internet, NOIR asks you first and reads nothing before. Messages that look like sign-in codes or bank messages are skipped as far as NOIR recognizes them. What was found stays on the phone for 30 days, outside backups. Appointments go into the phone's calendar, with a piece of the message in the notes unless you turn that off; if that calendar syncs, its provider receives them.
- **NOIR Dialer**: only if you install that app. During a call it uses the speech recognition, the model and the voice you chose in NOIR, and asks you first if one of them is on the internet. If you allow it there, your assistant can also read calls, messages and written-down recordings, and what it reads goes to the model you use.
- **Assistant role**: optional. When you open the assistant, Android gives NOIR a picture of the screen. It is kept in memory and only sent to the model you use if you ask about the screen.
- **Exact alarms**: optional automation scheduling where supported and explicitly enabled.

## Children, changes, and contact

NOIR is not directed to children under 13. This policy may be updated with the repository/application. Send questions about NOIR to Kat@K80.DEV. NOIR is based on [Agora](https://github.com/newo-ether/Agora), whose own policy does not apply here.
