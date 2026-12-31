# Privacy & Security

NOIR is a BYOK client. It does not operate a relay for chat completions: requests go from your device to the provider, model server, or tool endpoint you configure.

## Data stored on the device

Conversations, message trees, tasks, loops, memories, prompts, attachments, and tool media are stored in NOIR-managed databases/files. Ordinary settings use Android preferences. Secret settings normally use an AES-256-GCM envelope backed by the Android Keystore; legacy plaintext remains readable and encryption failure deliberately stores plaintext rather than losing the value.

Deleting app data or uninstalling the app removes app-managed data unless Android backup or an exported archive preserves it.

## Linux sandbox and shared storage

Installing the optional sandbox downloads a Linux filesystem. Package managers contact their configured repositories. Selected files can be copied into the sandbox without all-files access. If you enable shared storage and grant Android permission, commands can read, change and delete files under `/mnt/shared`. Command output can go to the configured model and networked commands can send files elsewhere. Disable the mount in sandbox settings or revoke the permission in Android settings.

## When data leaves the device

Only features you use create their corresponding traffic:

- chat, title, transcription, image, and embedding requests go to their selected model/provider
- web queries go to the selected search provider
- MCP calls go to enabled MCP servers
- [connections](connections.md) go to the services you connected, and only when the assistant uses their tools
- Conch or SSH operations go to configured devices
- Remote sends requests, answers and selected uploads to the configured Filo computer and receives history and requested images
- OpenAI and ChatGPT Account receive the conversation ID as a prompt cache key. Custom OpenAI endpoints receive it when caching is enabled
- update checks retrieve release metadata at app startup, at most once per day. While security updates (on from the start) or automatic updates are on, NOIR also checks every few hours on Wi-Fi and downloads new versions from GitHub
- After a crash, NOIR keeps one report on the phone and asks about it at the next start. If you agree, your email app opens with a draft addressed to `Kat@K80.DEV`. Nothing leaves the phone until you send that email, which also shows your email address. The report contains the stack trace, app and Android versions, device manufacturer and model, time, how much memory NOIR used, and limited diagnostic tags. It contains no conversation text or credentials.

Crash reports are never uploaded automatically and do not contain conversation text, credentials, or device identifiers. NOIR has no general analytics/telemetry path.

## Appointments and replies

If you turn this on, new messages from the apps and mailboxes you choose go to the model you choose, by themselves. NOIR asks before it uses a model on the internet for that. See [Phone assistant](assistant.md#appointments-and-replies).

## Translator

Nothing of a talk is stored. What is spoken goes to the model that listens, its text to the model that translates, and the translation to the voice. Each of them can run on the phone. See [Translator](translator.md).

## Meetings

Recordings, their text and the voices you let NOIR remember stay on the phone. How a voice sounds is stored encrypted, and only if you choose that for a person. If an online service or your own server writes a meeting down, the whole recording goes there. Asking your AI about a meeting sends its text to the provider of your model. See [Meetings](meetings.md).

## App lock

**Settings → Data Control → App lock** makes NOIR ask for your fingerprint, face or PIN when it opens. It uses the phone's own screen lock; NOIR never sees your PIN or fingerprint. You choose how long NOIR stays open after you leave it. After a restart of the app it always asks.

- It protects against someone who holds your phone while it is unlocked. It does not encrypt your chats. Android already encrypts the whole phone while it has not been unlocked since it was turned on.
- The app switcher no longer shows what was on the screen. Before Android 13 this also turns off screenshots of NOIR.
- The assistant asks as well, unless you turn on **Assistant without unlocking**.
- Tasks, sync and group chats go on. Notifications still show text, and their buttons work. You can hide them in Android's settings.
- While NOIR is locked, other apps such as the file manager cannot open files in the sandbox.
- If you remove the phone's screen lock, NOIR stays locked until you set one again.

## Backups and secrets

A `.noir` export is a ZIP archive. If you protect it with a password, all of it is encrypted, and nobody can open it without the password. If you do not, everything in it can be read, also API keys and other secrets that you include. Keep such a file private and delete copies you no longer need. See [Protect a Backup with a Password](import-export.md#protect-a-backup-with-a-password).

If you turn on [Copy in Nextcloud](import-export.md#keep-a-copy-in-nextcloud), automatic backups are also sent to the Nextcloud that you name, and to nobody else. They are encrypted with your backup password first. That Nextcloud can see when a backup was made, how large it is, and the model name of your phone, which is part of the folder name. The access is stored encrypted on the phone and is never in an export.

If you turn on [Copy on the NOIR server](import-export.md#keep-a-copy-on-your-noir-server) or tap **Back up now** there, encrypted backups go to the NOIR server that you signed in to. It cannot read them. It sees their size, their date and the model name of the phone.

The tokens of your [connections](connections.md) are never in an export or backup. API keys and connections go to your own NOIR server only if you turn on [key sync](noir-sync.md#sync-keys).

## Proxy and transport

The configured network proxy covers shared HTTP-client traffic, not direct SSH, on-device inference, or sandbox process networking. TLS and endpoint trust still matter. Conch application-layer encryption requires an API key; blank-key Conch uses plain JSON and relies on HTTPS for transport confidentiality.

Review the endpoint URLs, server certificates, provider terms, and tool permissions before sending sensitive content.
