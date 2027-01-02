# Context

Context settings control how much conversation history is available to each generation and what NOIR does when that history approaches the configured token budget.

## Context Window

**Default Context Window** is a token budget, not a message count. Available presets range from **4K** to **1M** tokens; the default is **32K**.

The budget includes the provider-visible request: system instructions, enabled tool definitions, attachment text or stored image transcription, and the selected conversation branch. NOIR estimates those costs locally, then keeps the newest complete messages that fit. A complete tool-call round is never split.

The context indicator in the chat bottom bar shows estimated usage. The estimate can differ from the provider's final token accounting because tokenizers and provider-side formatting vary.

A conversation can override the default context window from its advanced settings.

## Limits for Each Model

Models differ in how much they can read. Under **Limits for providers and models**, enter the size for a provider, for example 256K, or for one of its models. Presets go up to 1M, and you can type other values such as `200000`.

- NOIR uses the limit of the model that answers. Change the model in the middle of a chat and the budget changes with it.
- A limit for a single model counts before the one for its provider. Models without a limit use the Default Context Window.
- A chat's own context window still counts, but never beyond the limit of its model.

Limits follow a model or custom provider when you rename it, and are included in Settings backups.

## Visualize Context Roll-Out

Enable **Visualize Context Roll-Out** to dim messages that are outside the current provider-visible window. The messages remain in the conversation and can become visible to the model again after switching branches or increasing the budget.

## Context Compact

You find these settings under **Settings → Harness**. Context Compact summarizes older context into a durable Compact capsule while keeping recent messages verbatim. Original messages are not deleted.

- **Automatic compact** starts before a send would overflow the active budget.
- **Compact model** chooses a dedicated enabled model. Leave it on the current model to follow the conversation.
- **Recent messages to keep** preserves 0–20 recent messages verbatim after the Compact boundary.
- **Compact prompt** controls the summary instructions.
- **Media in compaction** decides for pictures, videos, PDF pages, pictures from tools and attached files whether the model that writes the summary gets them or only a short note, such as `[Video: trip.mp4]`. The chat keeps everything. Your model has usually said what was in them already, so the summary is faster and cheaper without them.
- **Also with Preserve Context** does the same when the summary goes on from the conversation as it was sent. A server of your own that keeps the conversation in memory may then have to read it again from the first medium on. Turn it off if that takes longer than sending the media.

### The notebook

A summary of a summary slowly forgets. So the model that compacts also writes down, line by line, what must last: facts, decisions, people, files and open tasks. These lines stay word for word in every later compaction. The latest tool calls are listed below them.

- Open **Notebook of this chat** in the menu of a chat to read, correct, add or delete lines. The model never drops lines that you wrote.
- The AI gets a tool, `look_back`, to open the notebook, every earlier tool call, its earlier thinking and the original messages of the same chat.
- Under **Settings → Harness → Memory and speed of long chats** you set how many tool calls are listed and how much earlier thinking may be opened, or switch the notebook off. A chat can have its own choice, in its notebook window.

The notebook is part of the compacted message. Backups and [sync](noir-sync.md) contain it.

### Speed

- **Compact early, in the background** does it after an answer, a little before the limit, so nobody waits for it later. It is on.
- **Compact model** can be a smaller, faster one. If it fails, the backup models of your chats are tried one after the other.
- **Shorten old tool results** sends only the beginning of long results that are several messages old. The AI can open them again. The cut moves only every fourth message, because each move makes a server read the chat again from there.
- **Read ahead while you type** lets Ollama and your own servers read the chat as soon as you start to type. NOIR does that only for servers with **Optimise for this server** on, see [Your own server](provider.md#your-own-server).

With your own llama.cpp server, NOIR keeps the beginning of a request the same, so that it can use its cache. If a second model or several chats push each other out of it, more slots (`--parallel`) and a larger cache (`--cache-ram`) help. Speculative decoding, where a small model guesses ahead, is also set in the server.

You can also open the context indicator in the chat bottom bar and choose **Compact context**. Manual Compact uses the same generation controls as a normal response: an empty composer shows Stop, while text or attachments can be sent into the queue and run after Compact finishes.

## Compact Capsules

Tap a Compact capsule to read its summary. The overflow menu can recompact or delete the capsule.

Deleting a Compact capsule removes only that summary boundary and reconnects the surrounding branch. It does not delete the original conversation messages.

!!! tip
    Use a smaller budget to reduce request size, or use Compact when a long conversation needs to preserve important earlier state without sending every old message verbatim.

!!! note
    Compact is a generated summary. Review important facts in the capsule before relying on it for long-running work.
