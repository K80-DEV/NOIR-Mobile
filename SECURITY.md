# Security

## Report a problem

Write to Kat@K80.DEV. Please do not open a public issue for something that can be used against
other people, and give us time to publish an update first. The app installs security updates by itself
unless you turn that off. Fixes are made for the newest version only.

## Good to know

- Keys and passwords are encrypted with a key that stays in the Android Keystore. Chats are protected by the
  encryption of the phone, not separately.
- After the AI has read something from outside, risky tools ask you first. It is told when a link led
  somewhere else, and asks before it opens something in your home network that you did not name.
- An update has to be signed with the same key as the installed app.
- WebUI without HTTPS can be read by others in the same network. Use it with HTTPS, and compare the fingerprint.
- Someone in the same network who enters many wrong passwords can block the first sign-in of a new browser at WebUI for
  a few minutes. A browser that signed in before has its own count and is not affected.
- MCP servers, shells and Phone Use do what you allow them to do.

The code is reviewed with the help of AI for each release. Nobody outside the project has audited it yet.
