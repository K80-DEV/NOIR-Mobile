# Local Sandbox

The integrated PRoot environment runs Linux commands on your device. Choose Alpine, Debian, or Ubuntu; each distribution keeps its own Linux system and installed packages.

## Availability

NOIR includes a Linux sandbox. Enable Local Sandbox and use sandbox links to share selected attachments under `/home/noir/attachments`. Picking files works without All files access. If you allow it, shared storage of the phone can be mounted at `/mnt/shared`.

## Choose and install a distribution

Open **Settings → Shell → Manage Local Sandbox**. If the selected system is not installed, open **Environment → Distribution** and choose Alpine, Debian, or Ubuntu. The selection applies immediately and is remembered on this device. Alpine is the default.

Choosing a distribution does not download it. Tap the **Install** row to download and install the selected Linux system. If installation fails, a temporary message explains why; use **Install** again to retry. Once the selected system is ready, the setup rows disappear and the dashboard shows the installed system. To choose a different distribution from an installed system, first reset the current environment; resetting deletes that system and its packages.

## Packages and files

The dashboard shows the selected distribution and version. Install, remove, or upgrade packages through the existing controls. Quick-install suggestions use that distribution’s package names: Alpine uses `apk` and `build-base`, while Debian and Ubuntu use `apt` and `build-essential`. Installed packages stay with their distribution.

All distributions share `/home/noir`, including attachments and your working files. Before version 0.9.3 this folder was called `/home/agora`; that name still leads to it. Switching distributions does not copy or remove those files. Programs installed inside a distribution, including virtual environments and compiled binaries, may depend on that distribution and may need to be installed again for another one.

The dashboard shows approximate private file usage for the selected Linux system and the shared home directory, including attachments. Shared storage is excluded. There is no enforced 2 GB sandbox quota; available space depends on the device’s remaining storage.

**Browse Files** opens the sandbox in the system file manager. To mount device shared files at `/mnt/shared`, turn on **Shared Storage**, review the warning and tap **Grant Storage Access**. After Android grants access, sandbox commands can read and modify these files.

## Links to files

The AI can link a file of the sandbox in its answer, such as `[report.pdf](/home/noir/report.pdf)`. Tap the link to save the file where you want. Hold it for a **Preview** inside NOIR (pictures, videos, PDF, text, code and web pages) or to open it in another app. A file in the shared storage is already on your phone, so a tap opens it. On the website, a click downloads the file, and the eye next to it shows a preview of text and pictures, and opens a PDF in a new tab.

Pictures appear in the answer itself when the AI writes `![chart](/home/noir/chart.png)`.

A file or picture that is only in the sandbox of your NOIR server is fetched from there, up to 64 MB.

The link leads to the file as it is now. If the file is changed or deleted, so is what the link gives you.

## Sync files with the NOIR server

With **Settings > Shell > Sandbox > Sync with the NOIR server**, the home folder of the sandbox on the phone and the one on your NOIR server hold the same files. It needs NOIR 0.9.4.1 or newer on the server, with its sandbox turned on, and automatic sync in the app. It is off until you turn it on.

- Files sync every two minutes while NOIR is open, and once when you leave it.
- A file or folder that is deleted on one side is also deleted on the other. If it was changed on the other side in the meantime, it stays.
- If both sides changed a file, the newer one keeps the name and the other stays next to it as "(other version)".
- If everything is gone on one side, or more than 20 files that make up over a quarter, NOIR asks first. Everything else syncs in the meantime. You can turn the question off.
- A new or reset sandbox is filled again from the other side.
- Left out: caches, installed packages, logins and keys, links, files over 64 MB, and files that a shell runs by itself, such as `.bashrc`.

## Back up the sandbox

An export or automatic backup can include your files and the installed systems. See [Import & Export](import-export.md).

## Reset an environment

**Reset Environment** deletes only the selected distribution’s Linux system and its installed packages. Shared home files and other distributions remain intact. The deleted system cannot be recovered through Undo; use **Install** if you want a fresh system for that distribution.

## Security boundary

PRoot runs a Linux userland; it does not provide a separate kernel or a hardware virtual machine and does not grant Android root. Commands run with the app’s granted access. VPN, private DNS, captive portals, or Android background policy can affect downloads and sandbox networking.

See [Agentic Tools](tools.md) and [Privacy & Security](privacy.md).
