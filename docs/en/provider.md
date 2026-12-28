# API Providers

Open **Settings → Providers**, then select a provider to edit its endpoint, protocol, credentials, or local models.

## Built-in Providers

NOIR includes configurations for OpenAI, Anthropic, Google Gemini, DeepSeek, DashScope/Qwen, OpenRouter, OpenCode Go, Groq, Chutes, Featherless, Mistral, Together AI, Ollama, and Local models. Provider catalogs and endpoint behavior can change independently of the app.

For a remote provider, the Base URL field shows its effective built-in default when no override is stored. Providers without a built-in endpoint may show a placeholder instead. A blank override resolves back to the provider default where one exists. Base URL edits save automatically after a 500 ms pause; there is no separate Save action.

### Account sign-in

Choose **ChatGPT Account** or **DeepSeek Account** to sign in with the corresponding service. ChatGPT Account always uses the Responses API. Available models, thinking levels and service tiers depend on the provider and model. **Fast** changes the service tier separately from thinking effort.

### Turn a provider off

The switch beside a provider in the list turns it off. Nothing is sent to it any more and its models are not on offer, but its keys, address, models and settings stay. Turn it on again and the models you had enabled are back. A chat, task or title that still uses it says that the provider is turned off; if you have set up backup models, the next one takes over. The switch is part of backups.

## Custom Providers

A custom endpoint can use an OpenAI-compatible, Google, or Anthropic protocol. Configure its Base URL and protocol to match the server. Model synchronization follows the selected protocol, and models can still be added manually when discovery is unavailable.

**Responses API** switches from Chat Completions to the provider's `/responses` endpoint. It is available for the built-in OpenAI provider and custom providers using the OpenAI-compatible protocol.

## API Keys

A provider can store multiple named API keys. Select the radio button beside one key to make it active for that provider. Keys can be added, edited, or deleted independently.

API keys are stored in preferences rather than the Room conversation database. `SecretCrypto` normally applies an Android Keystore AES-256-GCM envelope, but legacy plaintext remains readable and encryption failure falls back to plaintext rather than losing the value. Requests send the active credential only to the configured destination when needed. Because the Base URL determines the server contacted, verify custom endpoints carefully.

## OpenAI prompt caching

OpenAI and ChatGPT Account send the same conversation ID as `prompt_cache_key` across ordinary turns and tool calls. On a custom OpenAI-compatible endpoint, use **Advanced → Cache** to control this key. Turning it off omits the key and keeps the endpoint's usual system message format.

For GPT-6.2 and later, NOIR places reusable guidance at the beginning as a developer message. OpenAI and cache-enabled custom endpoints use this layout on both APIs. The service decides how many tokens it can reuse. Changes to the model, tools or early instructions can reduce cache reads. See [OpenAI prompt caching](https://developers.openai.com/api/docs/guides/prompt-caching).

## Anthropic Cache

For the built-in Anthropic provider and custom providers using the Anthropic protocol, **Advanced** appears below API Keys. **Cache** is on by default. While enabled, **Cache Duration** offers **5m** and **1h**, with **1h** selected by default. Each provider saves changes immediately.

Turning Cache off omits NOIR's top-level `cache_control` request marker and retains the selected duration for later. It does not disable caching added by a relay. Match the duration to your relay policy, or turn off NOIR's marker when the relay manages caching. Changing a custom provider to another protocol hides these controls without erasing their values.

## How much came from the cache

**Message Info** shows how much of a reply's input came from the provider's cache, and the share of the whole chat. **Settings → Usage** shows it over time. "Not reported" means that the provider does not say; it does not mean zero.

When less than half came from the cache, Message Info also names the likely cause. NOIR finds it by comparing the request with the one before in the same chat: a changed model, tools, system prompt or history, the current time in the prompt, a long pause, or a request that is too short. It is an estimate, and it is only known for replies made while the app was running since the request before.

## Spending Limits

Spending limits are off until you turn them on under **Settings → Usage**.

1. Turn on **Limit what models cost** and enter an amount for each day, each month, or both.
2. Add prices for the models that cost money: the price of a million input and output tokens, as your provider lists it. A price for a provider applies to all its models. Use one currency for everything.
3. Choose what happens at the limit. NOIR stops asking the models that cost money, or it only tells you. It also tells you once when 80 percent is reached.

Models without a price or with a price of zero go on working, and so do local models. A free backup model takes over when the selected model is stopped.

The amounts are estimates. They come from the token counts that providers report and the prices you enter. A reply that already runs is finished, so the total can end up a little above the limit. Images, speech and embeddings are not counted. Your provider's bill is what counts, so set a limit there as well if it offers one. A NOIR server has limits of its own.

## Your own server

For custom providers and Ollama, **Test my server** in the settings of the provider finds out how Strata, llama.cpp, Ollama or another server handles a chat that gets longer. It sends an invented list several times and measures the time to the first word. Nothing from your chats is used.

**Optimise for this server** is on by itself for addresses at home or in a VPN. If your own server has a public address, switch it on yourself. Leave it off for paid services. While it is on:

- The time no longer stands in the system prompt, where it changes with every message and makes the server read everything again. It stands at each message instead.
- Titles wait until your answer is finished, unless the server can answer two requests at once.
- After a test, NOIR decides about reading ahead, shortened tool results and sending earlier thinking back.

With a server you added yourself, each step with a tool goes back exactly as the model wrote it: its thinking, what it said, then the call. The server then does not have to read the chat again after each step.

Test again after you have changed the engine or the model. With two graphics cards, a single slot across both usually works best for one person: with one slot per card, a chat can land on the card that does not know it.

## Local Models

The **Local** provider imports chat models from GGUF files. Each entry has a model ID and alias, context size, temperature, Top P, and maximum output-token setting. An optional vision projector (`.mmproj`) adds vision support and is shown on the model row.

Use **Model Idle Retention** under Advanced to choose how long an unused local model stays loaded before NOIR unloads it. Deleting a local entry removes the app-owned model and projector copies. When an edit replaces or removes a projector, NOIR removes the old projector copy.

Optional exports can include provider secrets, but those secrets can be read by anyone with the file unless you protect it with a password. See [Models](models.md), [Local Models](local-model.md), [Import & Export](import-export.md), and [Privacy & Security](privacy.md).
