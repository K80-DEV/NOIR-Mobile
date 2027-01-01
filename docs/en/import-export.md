# Import & Export

Open **Settings → Data Control** to move or back up NOIR data.

## NOIR Archives

A `.noir` file is a versioned ZIP archive. Backups of version 0.8.7.8 and earlier end with `.agora`, those of a NOIR server with `.cairn`; NOIR opens all of them. Depending on the selected categories it can contain:

- conversations, runs, messages, Tasks, Loops, and related graph data;
- attachments, tool media, and draft media;
- active memory, saved memories, and Skills;
- system prompts;
- application settings and an imported custom font;
- [meetings](meetings.md) with their recordings, only when explicitly selected;
- the [local sandbox](sandbox.md): your files and the installed Linux systems, only when explicitly selected;
- provider API keys and other secrets, only when explicitly selected.

!!! warning "Protect archives that contain secrets"
    Without a password, everything in the archive can be read by anyone who gets the file, also included secrets. Store and transfer such a file as carefully as the original credentials.

## See Whether Automatic Backups Work

**Automatic backup** shows when the last one was made. If one fails, it says why and since when, for example because the folder is gone or the storage is full, and offers **Retry**. NOIR also sends a notification: at the first failure, when the reason changes, and again every three days.

## Protect a Backup with a Password

**Protect with a password** is on when you export. Choose at least 8 characters; a few random words are better than a short complicated password. The whole file is then encrypted, also its list of contents. When you import it, NOIR asks for the password.

**Nobody can open the file without the password.** There is no way to reset it, and NOIR cannot help. Keep it outside this phone, for example in your password manager.

For automatic backups, turn on **Encrypt automatic backups** and choose a password once. It also applies to the backup NOIR makes before an update. The phone keeps this password encrypted, so backups run by themselves and open on this phone without asking. On a new phone you need the password. Backups made earlier are not changed. To choose another password, tap the entry again; older backups keep the one they were made with.

Older versions of NOIR, Agora and other apps cannot open a protected backup. On a computer you can open it without NOIR: `scripts/open_backup.py` in the source code turns it into an ordinary ZIP file. The encryption is AES-256-GCM, with a key made from your password by Argon2id.

## Keep a Copy in Nextcloud

NOIR can also send every automatic backup to your own Nextcloud, so you still have it when the phone is lost or broken. Turn on **Encrypt automatic backups** first: only encrypted backups are sent. Then tap **Copy in Nextcloud**, enter the address, and allow the access in the browser. You do not type your Nextcloud password into NOIR.

- Use a Nextcloud user that is only for NOIR if you can, because this access can open everything that its user has.
- Large backups go in parts. When the connection breaks off, NOIR continues later with the parts that are missing.
- By default, NOIR waits for Wi-Fi without a data limit and keeps the newest seven backups there. Every phone has its own folder in `NOIR`. Nextcloud may keep deleted files in its trash for a while.
- If the certificate of your Nextcloud is one you made yourself, NOIR shows its fingerprint once and then accepts only this certificate.

To restore, choose **Import** on the phone. With the Nextcloud app installed, you can pick the file there directly; otherwise download it in the browser first. You need the password of the backup.

## Keep a Copy on Your NOIR Server

If you use your own NOIR server, it can keep the backups of the app, too. Sign in under **NOIR Sync**, turn on **Encrypt automatic backups**, and open **Copy on the NOIR server**.

- **Send automatic backups there** sends each one by itself, by default over Wi-Fi without a data limit, and keeps the newest seven. **Back up now** makes one at once, over any network, also without automatic backups.
- The phone encrypts the backup before it leaves. The server never gets the password, and it refuses a backup that is not encrypted. Whoever looks into the server sees only the size, the date and the name of the phone's folder.
- Backups go in checked pieces. When the connection breaks off, NOIR continues where it was.
- The list shows the backups of all your phones with this account. **Restore** fetches one, asks for its password if this phone does not know it, and then shows the same choices as any import. So a new phone only needs the sign-in and the password.
- If you sign in with another account, NOIR sends nothing there until you turn it on again.

Each account has 50 GB on the server, unless its owner chose something else. On the website you find the backups under **Settings → Connections → NOIR app**, where you can download and delete them. They are not part of the server's own backup.

## Import

Before a native import, NOIR loads a preview and lists the categories present. Choose **Merge**, **Replace**, or **Skip** independently for conversations, memories, system prompts, settings, API keys, meetings, and the local sandbox. An archive version the installed app does not support displays an error and disables the Import confirmation.

An import continues when you leave the app. A notification shows the progress and tells you when it is done or why it failed. **Cancel** works until NOIR starts to save. Nothing is changed before that. If Android ends the app during an import, NOIR tells you so the next time you open it.

## Import Only What Is New

With **Merge**, NOIR skips chats that have changed neither in the backup nor on this phone since you last imported them. So you can export again after a few new messages, and the second import takes only a moment. NOIR reads a chat again if you changed or deleted it here, or if the backup does not reliably tell when it changed. **Replace** always reads everything.

**Merge** also brings what you already have up to date. When something differs, the version that was changed last stays:

- **Chats:** the title, settings and edited messages come from the newer version. New messages from both are kept.
- **Memories and skills:** the newer version replaces the older one, including the active memory. Backups from older versions do not say when a memory was changed. From those, NOIR updates only memories that you did not change here since the last import.
- **System prompts:** a prompt that changed only in the backup is updated. If it changed on both sides, NOIR keeps both and marks the imported one.

A merge never deletes anything. Something you deleted on only one side is still there afterwards. **Settings** in the backup replace the ones here.

## Local Models

A backup with settings also remembers your local models: names, settings and which one is in use. The model files are not in it, because they are large.

When you import such a backup, NOIR looks for those models in its own lists and shows them with their size. All are selected. Clear any you do not want. The models download first, then the import goes on by itself. If your new phone has another chip, NOIR picks the version of the model that fits it.

**Continue without models** skips the rest, and a failed download never stops your chats from being imported. Models you added from your own files are only listed by name, so add those again yourself.

## Meetings

Tick **Meetings** in an export or in the automatic backup to include the texts and recordings. **Merge** adds what is missing and takes the version that was changed last. **Replace** makes the phone match the backup and deletes other meetings. How remembered voices sound is not included. Nothing is imported while a meeting is being recorded or written down.

## Local Sandbox

Tick **Local Sandbox** in an export or in the automatic backup to include it. The size shown is before packing, and there is no limit. Your files there may contain passwords or keys, so protect such a backup.

- **Merge** keeps the newer version of each of your files, adds what is missing and deletes nothing. A Linux system with its packages cannot be merged, so one that is already installed here stays as it is, and a missing one is added.
- **Replace** takes your files and the Linux systems from the backup. Linux systems that are not in the backup stay.

Sandbox links in old chats are not restored, but the files are in `/home/noir/attachments`. Shared storage is never included. If a command is still running in the sandbox, the backup is made without it and NOIR tells you.

If someone changed a backup so that files would end up outside the sandbox, NOIR leaves those out, imports the rest and warns you. A damaged backup is refused, and nothing is changed. Older NOIR versions and Agora may not open a backup that contains the sandbox.

## ChatGPT and Claude Imports

ChatGPT and Claude export ZIP files can be imported directly. Preview the export and choose which conversations to import.

- **Merge** keeps other existing conversations and imports the selected conversations.
- **Replace** deletes all existing conversations and keeps only the selected imported conversations. NOIR shows a second destructive confirmation before it starts.

These imports also continue when you leave the app, but they cannot be canceled. Claude attachment records may contain metadata without the original attachment bytes, depending on the source export.

## Kai Imports

In Kai 9000, open Settings, export and keep **Conversations** selected. Then choose **Import from Kai** in NOIR and pick `kai-settings.json`. Choose the chats, and whether to import Kai's memories and system prompt.

A Kai import only adds. If you import a newer export, chats that are already here get only their new messages. Kai saves no more than the last 20 exchanges of a chat and no time per message, so NOIR gives the messages the time of the chat in their order. Memories go into a file of their own, and the system prompt appears in your list as "Kai" without being selected.

A Kai export can contain API keys and passwords in plain text. NOIR does not import them, nor accounts, tasks or MCP servers. Keep that file private and delete it when you no longer need it.

## Kate (Alexandria) Imports

Choose **Import from Kate (Alexandria)** and pick the exported JSON file. NOIR reads version 1 of the format, `assistant-portable-export`.

- Chats keep their titles, their order and the time of each message. If you import a newer export, chats that are already here get only their new messages.
- Memory notes and past tasks go into one memory file, `kate-memories.md`. Past tasks are only history. They never become tasks that run.
- The format can name attachments without containing them. NOIR then shows the name of the file as not available.

## Automatic Backup

WorkManager can create periodic backups with a selected destination, schedule, category set, and retention policy. Android background scheduling is best-effort; battery policy and storage access can affect timing.

To encrypt them, see [Protect a Backup with a Password](#protect-a-backup-with-a-password).

See [Privacy & Security](privacy.md).
