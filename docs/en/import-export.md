# Import & Export

Open **Settings → Data Control** to move or back up NOIR data.

## NOIR Archives

A `.agora` file is a versioned ZIP archive (currently format version 4). Depending on the selected categories it can contain:

- conversations, runs, messages, Tasks, Loops, and related graph data;
- attachments, tool media, and draft media;
- active memory, saved memories, and Skills;
- system prompts;
- application settings and an imported custom font;
- the [local sandbox](sandbox.md): your files and the installed Linux systems, only when explicitly selected;
- provider API keys and other secrets, only when explicitly selected.

!!! warning "Protect archives that contain secrets"
    Included secrets are stored unencrypted inside the archive. Store and transfer that file as carefully as the original credentials.

Before a native import, NOIR loads a preview and lists the categories present. Choose **Merge**, **Replace**, or **Skip** independently for conversations, memories, system prompts, settings, API keys, and the local sandbox. An archive version the installed app does not support displays an error and disables the Import confirmation.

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

## Local Sandbox

Tick **Local Sandbox** in an export or in the automatic backup to include it. The size shown is before packing, and there is no limit. Your files there may contain passwords or keys, so protect such a backup.

- **Merge** keeps the newer version of each of your files, adds what is missing and deletes nothing. A Linux system with its packages cannot be merged, so one that is already installed here stays as it is, and a missing one is added.
- **Replace** takes your files and the Linux systems from the backup. Linux systems that are not in the backup stay.

Sandbox links in old chats are not restored, but the files are in `/home/agora/attachments`. Shared storage is never included. If a command is still running in the sandbox, the backup is made without it and NOIR tells you.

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

## Automatic Backup

WorkManager can create periodic backups with a selected destination, schedule, category set, and retention policy. Android background scheduling is best-effort; battery policy and storage access can affect timing.

See [Privacy & Security](privacy.md).
