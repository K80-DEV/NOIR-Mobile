# Meetings

NOIR records a meeting, or takes in a recording that you already have, and writes down who said what. Open the side menu and choose **Meetings**.

Ask first: in many places everybody has to agree before a conversation is recorded.

## Choose what writes

In the options of the meetings, choose one of these:

- **On this phone.** The sound stays here. NOIR recommends models that fit the phone and shows whether they run on the processor, the graphics chip or the AI chip.
- **An online service.** The whole recording is sent there, which costs money. Each service shows the model that suits meetings best.
- **Your own server.** Anything that works like the OpenAI interface for transcription, such as whisper.cpp, Speaches or LocalAI.

To tell voices apart on the phone, download the two small models for it. ElevenLabs, Deepgram, Mistral, Gemini and one model of OpenAI can do it themselves.

## Record

Recording goes on with the screen off, and a notification shows it. You can pause and mark moments. With **Write along while recording** the text appears during the meeting and you can correct it at once. Turn it off on a slow phone. The text is then written afterwards.

## Correct

- Tap a name to change it, to say that it was someone else, or to join two people that are one. Your corrections also change how strictly NOIR compares voices in this recording.
- If people say their name, as in "Hi, I'm Dana", NOIR uses it. Your own names always win.
- **Remember this voice** recognizes the person in later recordings. How the voice sounds is stored encrypted, only on this phone. Ask the person first.
- Tap a text to correct it. NOIR remembers names and terms, and corrects the same mistake from then on.
- **Write it down again** listens to the whole recording once more, also with another model. It helps to say how many people spoke.

## Noise

**Remove noise** helps with fans, traffic and wind. It can also swallow words. The recording itself is never changed, so you can try both.

## Keep and delete

The options can keep only the newest recordings, or delete them after some days or months, with or without the text. You can protect a meeting from that.

Tick **Meetings** in an [export](import-export.md) or in the automatic backup to include text and recordings. Videos are not included. How remembered voices sound is never in a backup.

## The same in the browser

A [NOIR server](noir-sync.md) has the same page under **Meetings**. There, "on this server" means that the server does the work. Meetings are not synced between the app and the server.

## Credits

NOIR contains none of the speech models. It downloads the ones you choose:

- Telling voices apart: pyannote segmentation 3.0 (MIT, © 2022 CNRS) and CAM++ from 3D-Speaker (Apache License 2.0)
- Removing noise: GTCRN by Rong Xiaobin (MIT)
- Running them: [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) (Apache License 2.0)
- Writing: Parakeet by NVIDIA (CC BY 4.0), SenseVoice and Qwen3-ASR by Alibaba, under the terms on their pages
