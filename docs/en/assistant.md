# Phone assistant

NOIR can be the assistant of your phone. The assistant button or gesture then opens a small panel over the app you are using. You can talk or type.

NOIR can also wait for you to say the name of your assistant: see [Listen for the Name](ears.md).

## Set up

1. Open **Settings → Phone assistant** and tap **Choose**. Select NOIR under **Digital assistant app**.
2. Allow the microphone. The other permissions are optional, and each one saves you a step:
   - **Contacts**: call and message people by name.
   - **Calls** and **Text messages**: call and send SMS right away. Without them, the phone or messaging app opens filled in.
   - **Calendar**: save events and hear what is coming up.
   - **Reply to messages**: read new messages and answer them without opening the app. Android opens its own page for this; back in NOIR, choose the apps.
   - **Phone Use**: press Send in other messengers, and tap and type in other apps.
3. To talk, choose speech to text and a voice in **Settings → Voice**. The assistant uses the same settings.
4. If you like, choose a small, fast model for the assistant only, and a prompt of its own under **Prompt**: the same as your agent's, a short version that a model writes and you can edit, or another one.

Android may refuse text messages, notification access or the accessibility service with "Restricted setting" for apps that were not installed from a store. Open Android's app info for NOIR, tap the three dots and choose **Allow restricted settings**, then try again.

Chats from the panel have their own **Assistant** tab in the chat list, so that short questions do not fill it. A chat moves to the normal list when you write in it in the app, and you can move chats either way by hand. When your agent searches old chats, it chooses which kind to look in. **Behavior → Delete old assistant chats** is off until you choose a time.

The panel does not touch what you have typed in the app but not sent.

## What it can do

- Call people, and send SMS, WhatsApp, Signal, Telegram and email messages.
- Read new messages and reply to them.
- Start navigation, or show a place or the way there.
- Set and turn off alarms, set timers, read the calendar and add events.
- Open apps and web pages, play music, change volume and brightness, use the flashlight and open settings pages.
- Use your other NOIR tools, such as web search, memories and MCP servers.
- Do almost anything else in other apps, once Phone Use is set up. The panel hides meanwhile.

These phone actions also work in normal chats while NOIR is your assistant. Scheduled tasks cannot use them.

## When it asks first

Choosing NOIR as your assistant allows the direct actions, so they normally happen without another question. NOIR asks before a call or message only if web pages, files, messages or other services were read in that chat and you did not name the person yourself. That way a page cannot make it write to a stranger. Turn on **Ask before calls and messages** to be asked every time.

Before it taps and types in other apps, it asks once per task. **Control apps without asking** turns that off.

Questions appear in the panel, which comes back for them if it was hidden. During a voice conversation they are read out, and you can answer by voice. Shell commands are only approved with a tap.

Nothing is sent or called while the phone is locked.

## Sign-off

What the agent sends for you ends with "Sent via NOIR, my personal AI assistant" and "- Agent for You", with the names you set. That includes texts you dictate word for word. Change or turn it off under **Settings → Profile → Messages sent for you**, for everything or for one app, one address or one person. You can also just say it: "no sign-off when I write to Sam".

## Appointments and replies

NOIR can look at new messages and mail, and offer what follows from them. All of it is off until you turn it on under **Appointments & replies**, where you also choose the apps and mailboxes.

- **Appointments**: NOIR asks before it adds one, or adds it by itself and shows Undo. A later message that moves or calls it off changes the same entry. If that message comes from another chat or address, NOIR always asks. The notes of the entry can hold a piece of the message.
- **Replies**: if somebody wants an answer, NOIR asks. **Write it for me** makes a draft. You see the exact text, who gets it and from which app or address, and can change it. Only **Send** sends it.
- **Not now**: 15 minutes, 1, 4 or 8 hours, or the rest of the day, for that subject, that app, that kind or everything. NOIR goes on looking and tells you once at the end what you have not settled yourself, or it rests until then. You can also tell your agent.

A notification shows only what the app put in it, for mail often just the beginning. To have whole mails looked at, connect the mailbox under **Settings → Connectors**. Mail is checked every 15 minutes or less often, and Android may delay that to save battery.

The model that looks at messages has no tools and only fills in a form, which NOIR checks. So a message cannot make it send, open or change anything else. Messages with sign-in codes and from banks are skipped before any model sees them, as far as NOIR recognizes them. If the model is on the internet, NOIR tells you where the messages would go and reads nothing until you agree. What was found stays on the phone for 30 days and is not in backups.

## Messages in other messengers

To answer someone, NOIR uses the Reply button in the notification of their message, as a smartwatch does. That works in WhatsApp, Signal, Telegram and most other messengers, and no app opens. It needs **Reply to messages**, and the notification must still be there.

Android gives this access for all notifications at once. NOIR only looks at the apps you switched on, only at notifications that can be answered, and only when you ask. For replies it keeps no list of them; [Appointments and replies](#appointments-and-replies) work differently and are off until you turn them on. What it reads goes to your model, like everything else in the chat.

Email goes out through an account you connected under **Settings → Connectors**, if that account may send. With several, NOIR asks which one.

For a new message, WhatsApp, Signal and Telegram have no way to send for another app. The same goes for email without a connected account. NOIR opens the right chat with your text, and Phone Use presses Send. It checks that exactly your text is in the field first, and that it is gone afterwards. If it cannot, it says so and leaves the message there for you. Signal and Telegram need the person in your phone's contacts, with that app's entry.

With Shizuku or Shevery and the background screen of Phone Use turned on, this happens on a screen you do not see. If an app refuses that, it opens in front as before.

## Screen, contacts and lock screen

When the panel opens, Android gives NOIR a picture of the screen. It stays in memory and is only sent to your model if you tap **Ask about screen**, or if you ask about the screen in words and that switch is on.

Contacts are only searched when you ask for someone. The name and number go to your model, and so do the calendar entries it reads for you.

On the lock screen the assistant does nothing until you allow it. Anyone holding the phone could then use it.

Android also sends dictation requests of other apps to the assistant. NOIR passes them on to the speech service that is already on your phone.
