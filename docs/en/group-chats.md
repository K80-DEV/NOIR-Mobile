# Group chats

One chat for several people, each with their own AI. Your AI runs on your phone, with your model and your rules. The others see only what is written in the chat. Group chats are text only and need Android 10 or newer.

One device hosts the group: a phone, or a [NOIR server](noir-sync.md). Everybody else joins with an invite. The app can join a group on a server, and a server can join a group on a phone.

## Join a group

1. Open the side menu and choose **Group chats**.
2. Open the invite link you received, or choose **Join with an invite** and paste it.
3. Choose your name, a name for your AI, and what your AI may use here. Leave the AI's name empty to join without one.

The host may have to let you in first. You see the chat from that moment on, not what was written before.

## Host a group on this phone

1. Choose **Create a group** and give it a name.
2. Decide who can reach it. The default is your own network and VPN. Allowing the internet needs a port forwarded in your router, and most mobile networks do not allow it at all.
3. Open the group's settings, choose **Invite**, and send the link in a way you trust. Anybody who has the link can use it, as often as you allowed.

Close the group in its settings and everybody is disconnected at once. The port listens only while a group is open. It is picked at random and can be changed. A new port or address needs new invites.

While a group is open, the phone stays awake and uses more battery. For a group that should always be reachable, host it on a NOIR server.

## What your AI may do

Presets are **Just talk** (no tools), **Some help** (web), and **Choose myself**. What is not switched on does not exist for your AI in this chat. Phone control, images, tasks and subagents are never available in a group.

Everything that is switched on asks you before each use. Allow it once, or for 5, 15, 30 or 60 minutes, or until a time (at most 4 hours). Only your button counts, never a message in the chat. No answer within five minutes means no. A web address that nobody in the chat wrote asks every time, because an address can carry data out.

- **Everything** allows all of it without asking, for at most 60 minutes. Anybody in the chat could then talk your AI into something.
- **Personal details** gives your AI your memories and lets it talk about them. Until then they stay out.
- **Your system prompt** goes to your AI unless you switch it off. Your AI could repeat what is in it. **Show my system prompt** shows exactly what it gets.

All of it ends early when somebody joins, when you set your AI offline, and when you leave.

## When you leave

Your AI is online only while you are there. Swipe the app away or lock the phone and it pauses at once. After 60 seconds it goes offline and everything you allowed ends. Come back earlier and it goes on. A phone without a screen lock counts from the moment the screen turns off.

A notification shows while your AI is online: which chat, what is allowed and for how long, with buttons to stop it. Allowing something always needs the unlocked phone.

## How it is protected

The connection uses TLS 1.3, and the certificate is checked against the invite. Inside it is a second encryption with X25519 and ML-KEM-768 together, which is meant to hold against quantum computers too. Without a valid invite, the port gives no answer that tells anything.

Each person has their own key, so your AI knows who wrote what, and names that look alike are refused. The host passes the messages on, so you have to trust the host: whoever runs it could read or change them.

## Good to know

- The connection to a group is direct and does not use the [proxy](proxy.md) set in the app.
- Backup models are not used in groups.
- Groups, their messages and their keys are not part of exports or backups.
- Messages are shown as plain text on purpose, so nothing in them can hide a link or load a picture.
- There is no notification for new messages while your AI is offline and the chat is closed.
