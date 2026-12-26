# Voices and speech recognition

NOIR can read answers aloud and write down what you say. Both are under **Settings → Voice**, as *Text to speech* and *Speech recognition*. You can save several entries for each and switch between them.

## Choosing a voice

Tap **Voice** to open the list and type to search it, for example `female en`. NOIR looks for every word you type.

If you use a service, NOIR asks it for its voices the first time you open the list. **Load from the service** asks again. Featherless, OpenRouter, Together, Mistral, ElevenLabs and most servers of your own that work like OpenAI can answer. For the others you see the voices NOIR knows.

A voice that is not in the list, such as one you cloned, works too: type its name or ID and tap **Use “…”**. It then stays in your list for this service and model. These lists stay on this phone and are not in backups. The voice you chose is.

## Voices from other apps

The type *Android system* uses voices that other apps add to Android. Under **Voice app** you choose which app speaks, without changing the setting of your phone. F-Droid has several such apps.

## Bringing your own model

Under *On-device*, **Bring your own model** adds a voice or a model for speech recognition from a file. **Find models** opens the collection of sherpa-onnx, which has hundreds of them.

1. Download a model. Leave it packed.
2. Tap **Choose files** and pick it. Several files can be picked together.
3. NOIR finds out what it is, tries it, and selects it.

| For | Works |
| --- | --- |
| Voices | Piper, VITS, MMS, MeloTTS, Kokoro, Kitten, Matcha (with a vocoder), Kokoro in LiteRT format |
| Speech recognition | Whisper, Parakeet and other NeMo models, Zipformer, Moonshine, Paraformer, SenseVoice, Qwen3-ASR, LiteRT models |

The files must be ONNX files that were made for sherpa-onnx, as ZIP, TAR, TAR.BZ2 or TAR.GZ, or a LiteRT file. GGUF, safetensors and streaming models do not run here.

Piper, Kitten and Matcha voices know sounds and no letters. For English, NOIR turns text into sounds and downloads a list of words for that once (6 MB, from Hugging Face). Voices in other languages work if their archive contains a `lexicon.txt`, or if they read letters by themselves, as the MMS voices do.

The first try happens in a process of its own. A broken model can only end that one, not NOIR. A model for speech recognition can also be used for meetings and for the translator.

Your own models are not in backups, because they can be large. Import them again on a new phone. Please look at the licence of a model before you use it: some are not for commercial use.
