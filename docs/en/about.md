# About

**Status: Beta.** Security-audited across nine documented rounds with regression tests; review continues in places. Still, do not expose the server to the public internet yet — run it on your LAN or behind a tunnel you control. Multi-factor authentication is integrated and lands in a future release.

Open **Settings → About** to see the installed version, build information, project links and licenses, and the update status.

## Updates

NOIR checks for updates only when you ask it to, or when you turn on automatic checks. The check looks at the [releases of NOIR Mobile](https://github.com/K80-DEV/NOIR-Mobile/releases) at most once a day. It installs nothing.

## Feedback

After a crash, NOIR keeps one report on the phone and asks about it at the next start. If you agree, your email app opens with a draft addressed to `Kat@K80.DEV`. Nothing leaves the phone until you send that email, which also shows your email address. The report contains the stack trace, app and Android versions, device manufacturer and model, time and limited diagnostic tags. It contains no conversation text or credentials.

For data handling and network destinations, see [Privacy & Security](privacy.md).

## License

NOIR Android: Copyright (c) 2026 K80-DEV, released under the [GNU General Public License v3.0](../../LICENSE) — the repository's LICENSE file and change notice are authoritative.

NOIR is a modified version of [Agora](https://github.com/newo-ether/Agora) by Newo Ether and is not an official Agora release. Upstream license history (Agora, not NOIR): v2.2.0 and later are released under the [GNU General Public License v3.0](https://github.com/newo-ether/Agora/blob/master/LICENSE), and versions up to v2.1.0 remain available under their [original MIT License](https://github.com/newo-ether/Agora/blob/9fc92fc3518c880158111ae1e9534ed8ffd09c6d/LICENSE). That is a version-based history of the upstream project; NOIR's own license is the GPL-3.0 stated above.

Redistributors must keep the copyright and license notices, state that they changed the files, and make the corresponding source available under the same license.
