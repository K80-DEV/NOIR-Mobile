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
4. If you like, choose a small, fast model for the assistant only.

Android may refuse text messages, notification access or the accessibility service with "Restricted setting" for apps that were not installed from a store. Open Android's app info for NOIR, tap the three dots and choose **Allow restricted settings**, then try again.

Chats from the panel are normal chats and appear in the app. The panel does not touch what you have typed in the app but not sent.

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

## Messages in other messengers

To answer someone, NOIR uses the Reply button in the notification of their message, as a smartwatch does. That works in WhatsApp, Signal, Telegram and most other messengers, and no app opens. It needs **Reply to messages**, and the notification must still be there.

Android gives this access for all notifications at once. NOIR only looks at the apps you switched on, only at notifications that can be answered, and only when you ask. It keeps no list of them. What it reads goes to your model, like everything else in the chat.

Email goes out through an account you connected under **Settings → Connectors**, if that account may send. With several, NOIR asks which one.

For a new message, WhatsApp, Signal and Telegram have no way to send for another app. The same goes for email without a connected account. NOIR opens the right chat with your text, and Phone Use presses Send. It checks that exactly your text is in the field first, and that it is gone afterwards. If it cannot, it says so and leaves the message there for you. Signal and Telegram need the person in your phone's contacts, with that app's entry.

## Screen, contacts and lock screen

When the panel opens, Android gives NOIR a picture of the screen. It stays in memory and is only sent to your model if you tap **Ask about screen**, or if you ask about the screen in words and that switch is on.

Contacts are only searched when you ask for someone. The name and number go to your model, and so do the calendar entries it reads for you.

On the lock screen the assistant does nothing until you allow it. Anyone holding the phone could then use it.

Android also sends dictation requests of other apps to the assistant. NOIR passes them on to the speech service that is already on your phone.
