# About

**Status: beta.** NOIR is made for use at home and over a VPN. The code is tested and reviewed before each release, but nobody outside the project has audited it yet.

Open **Settings → About** to see the installed version, build information, project links and licenses, and the update status.

## Updates

NOIR looks at the [releases of NOIR Mobile](https://github.com/K80-DEV/NOIR-Mobile/releases) when you ask it to. While security updates or automatic updates are on, it also looks every few hours on Wi-Fi.

**How updates are installed** has four ways:

- **Android installer**: Android asks you to confirm. From Android 12 on it often skips the question once NOIR has updated itself.
- **Shizuku/Shevery**: installs without a question while one of them is running. NOIR can start Shevery itself, see [Tools](tools.md).
- **Root**: the same on a rooted phone.
- **Browser**: opens the release on GitHub, and you install it yourself.

Before it installs anything, NOIR checks that the file is a newer NOIR signed with the same key. NOIR closes during an update and shows a notification when the new version is ready.

If you install an update while something is running, it goes on when NOIR is back:

- An answer goes on below the part that was already written. A loop does the same with the turn that was cut off.
- A long task starts its next step at once. A saved task goes on in the same chat, with what it has already done.
- The AI hears that the update cut it off. It checks tools that had not finished before it runs them again.
- Subagents do not go on. The AI that started them goes on and knows that their result is missing.
- What you stopped yourself stays stopped. After a crash, or when Android ends NOIR, nothing goes on by itself.

**Install updates automatically** is off at first. When it is on, NOIR makes a backup, and installs it while you are not using the app and nothing is running. If the backup fails, it does not update. It never cuts off the AI: answers, tasks, commands in the background, downloads, backups and long tasks younger than a day come first, also before a security update. NOIR looks once more right before it installs. It always takes the newest version that has been out for the time you set.

**Security updates** are on from the start, even while automatic updates are off. NOIR installs the latest security update as soon as it finds it, and no newer normal version along with it. Android may still ask you to confirm. With **Browser** selected, NOIR only reminds you once a day. If neither Shizuku nor Shevery is running, the Android installer takes over.

Turning security updates off takes two minutes on purpose. NOIR can hold your chats, your keys and access to your phone and server, and once a fix is public, everyone can see what it repairs.

The backups made before updates are next to the automatic backups and contain the same parts. Their names begin with `NOIR_before_update_`. NOIR keeps as many as you choose.

## Feedback

After a crash, NOIR keeps one report on the phone and asks about it at the next start. If you agree, your email app opens with a draft addressed to `Kat@K80.DEV`. Nothing leaves the phone until you send that email, which also shows your email address. The report contains the stack trace, app and Android versions, device manufacturer and model, time and limited diagnostic tags. It contains no conversation text or credentials.

For data handling and network destinations, see [Privacy & Security](privacy.md).

## License

NOIR Android: Copyright (c) 2026 K80-DEV, released under the [GNU General Public License v3.0](../../LICENSE) — the repository's LICENSE file and change notice are authoritative.

NOIR is a modified version of [Agora](https://github.com/newo-ether/Agora) by Newo Ether and is not an official Agora release. Upstream license history (Agora, not NOIR): v2.2.0 and later are released under the [GNU General Public License v3.0](https://github.com/newo-ether/Agora/blob/master/LICENSE), and versions up to v2.1.0 remain available under their [original MIT License](https://github.com/newo-ether/Agora/blob/9fc92fc3518c880158111ae1e9534ed8ffd09c6d/LICENSE). That is a version-based history of the upstream project; NOIR's own license is the GPL-3.0 stated above.

Redistributors must keep the copyright and license notices, state that they changed the files, and make the corresponding source available under the same license.

## Support NOIR

NOIR is free. If it helps you, you can support K80.DEV on
[GitHub Sponsors](https://github.com/sponsors/K80-DEV) or [Buy Me a Coffee](https://buymeacoffee.com/k80.dev).
