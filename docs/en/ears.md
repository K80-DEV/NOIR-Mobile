# Listen for the Name

NOIR can wait for you to say the name of your assistant, also with the screen off. You find it in **Settings > Phone Assistant > Listen for the name**. The name is the one you gave your assistant, and it changes with it. This page uses Nova as an example.

## What you say

| You say | What happens |
| --- | --- |
| "Nova, what's the weather like?" | NOIR answers aloud. For a few seconds you can go on without the name. |
| "Nova" | A short sound, then NOIR listens. |
| "Nova, need you on standby" | Only waits for the name. Nothing is kept. |
| "Nova, need your ears" | Also writes down everything that is said around you. Then ask: "Nova, what did they say about Friday?" |
| "Nova, need your eyes and ears" | The camera is ready too. Ask about something in front of the phone. It writes along as well. |
| "Nova, need your eyes" | Only the camera. The microphone is off, so open NOIR to talk or use the notification to stop. |
| "Nova, record" | NOIR says that it records, and starts: sound, or video with sound if its eyes are open. |
| "Nova, save it" | The recording ends and is kept. "Stop recording" does the same. |
| "Nova, delete it" | The recording ends and is thrown away. "Nova, bring it back" undoes that for 24 hours. |
| "Nova, lock it up" | A recording is saved, and everything ends. If the app lock is on, NOIR asks for your fingerprint the next time. |

You can also start it by talking: open the assistant and say that you need its ears, or that you need it on standby. Say how long if you like. You do not have to use these exact words: the AI works out what you mean. The phone vibrates briefly when it hears its name. This needs **Phone actions** to be on and NOIR to be the assistant of your phone.

The answers use the voice, the speech recognition and the model that you set for voice chat and for the assistant.

## Setting it up

1. Download the small model, about 9 MB with a noise filter.
2. Tap **Teach** and say the name three times. This is worth it: it helps a lot with unusual names and with accents.
3. Tap **Start**. Android only allows this while NOIR is open or its panel is.

If the name is missed often, teach it again where you will use it, or choose **Easy**. If NOIR answers when nobody called, choose **Strict**.

**Model:** the small one uses the least battery. If you have downloaded a bigger speech model for this phone, you can choose that one. It understands more languages, but it works harder.

## Writing everything down

With "need your ears", or **Write everything down** on the page, NOIR writes down what is said. You find the text under [Meetings](meetings.md), with the settings you made there. The sound stays on the phone while NOIR writes along, and is deleted once the text is complete. Say "record" if you want to keep the sound. While you talk with NOIR, it does not write along; that is in the chat.

This uses more battery than standby. If the speech recognition of Meetings is an online service, it gets everything that is said, and NOIR asks you about that separately. **Everyone who is heard has to agree.**

## In the car

Choose your car, or a headset, under **Start with Bluetooth**. NOIR is then on standby as long as it is connected. Nothing of NOIR runs before that.

Android only lets the assistant of your phone turn on the microphone by itself, so choose NOIR as the assistant. If Android still refuses, you get a notification, and one tap on it starts listening. NOIR uses the microphone of the phone, so music keeps playing normally.

A drive needs one fingerprint: tap **Fingerprint** in the notification. After that, NOIR answers on the locked phone until listening ends, for at most eight hours. With **Always**, it also answers without one, but then it can only talk and search the web. Shell commands, files, tasks and the control of other apps still need an unlocked phone. You can change this under **While the phone is locked**.

Set it up before you drive, and keep your eyes on the road.

## Recordings

They appear under [Meetings](meetings.md), and the sound is written down there with the settings you made for meetings. During a recording NOIR hears its name, but it does not answer aloud. Listening ends at the latest four hours after your time limit. A recording also ends, and is saved, when the battery is low or the phone is almost full. A video takes about two gigabytes per hour. For a moment it needs the same room again to put picture and sound together.

Videos stay inside NOIR. They are not part of backups, so share the ones that matter.

**Everyone who is recorded has to agree.** In many places the law demands it.

## Battery

NOIR works in steps. It checks whether it is loud, then whether that is a voice, and only then whether it is the name, and only at the start of a sentence. Even so, the phone cannot sleep fully while it listens. After ten minutes or more without a charger, the page shows what the phone used during that time.

It stops by itself after the time you chose, and when the battery is down to 15 percent. It takes a break during calls, voice chats and recordings that you start yourself.

## Privacy

- Until the name is heard, sound is only in memory, for about two and a half seconds after someone starts to speak. It is not stored or sent, unless you let NOIR write everything down.
- After the name, the sentence is written down with your speech recognition. If that is a service on the internet, it gets the sentence, also after a false alarm, and what you say while you teach the name. The page then warns you, names the service, and asks you once before anything starts.
- The camera is only on while it takes a picture or a video. Pictures go to the model of your assistant. If that runs on the internet, so do they. They stay in the chat.
- Android shows its microphone sign the whole time, and NOIR shows a notification with **Stop**.
- **A voice is not a lock.** Anyone can say the name. While the phone is locked, NOIR only answers after a fingerprint, unless you change that.

## Credits

The small model is [Zipformer KWS zh-en 3M](https://github.com/k2-fsa/sherpa-onnx/releases/tag/kws-models) by the authors of icefall and sherpa-onnx (Apache License 2.0). NOIR downloads it only when you ask. The noise filter for cars is GTCRN by Rong Xiaobin (MIT).
