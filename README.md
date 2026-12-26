<div align="center">
  <img src="app/src/main/assets/noir-emblem.svg" alt="NOIR" width="112" />
# NOIR Android
Android client for [NOIR](https://github.com/K80-DEV/noir) — your own self-hosted AI home.
The app runs locally, and pairs with your own NOIR server for sync, tasks and approvals.

**Status: Beta.** Security-audited across nine documented rounds with regression
tests; review continues in places. Still, do not expose the server to the public
internet yet — run it on your LAN or behind a tunnel you control. Multi-factor
authentication is integrated and lands in a future release.

[GPLv3 license](LICENSE) · [Manual](docs/en/index.md) · [NOIR server](https://github.com/K80-DEV/noir)
</div>

## What this is

NOIR for Android is an open-source AI client (GPL-3.0) modified from
[Agora](https://github.com/newo-ether/Agora) by Newo Ether. Chat history lives on
your device by default. Bring your own provider, connect to your own NOIR server,
or run a GGUF model on the phone itself. Everything network-facing is optional and
off until you turn it on.

## What makes it NOIR

These are the features this fork added on top of Agora. All of them need your own
[NOIR](https://github.com/K80-DEV/noir) server; none of them is required for the
app to work standalone.

| With your own NOIR server | What you can do |
| --- | --- |
| **Two-way sync** | Chats with branches, attachments and full history move between the server website and the phone; switch models mid-chat and keep going. If both sides changed the same thing, the app asks which version to keep. |
| **Tasks on either side** | Save a prompt to run on the phone, on the server, or server-then-phone — manually, once, or on a schedule. |
| **Command approvals** | The server asks before it runs something on your machine; you approve or deny from the phone, in chat or on the approvals screen. |
| **Push messages** | Optional UnifiedPush delivery, so tasks and approvals can reach the phone while it is closed. |
| **Usage and cache transparency** | Per-model, per-day token and cache accounting in **Settings → Usage**. The model's own limits still apply. |
| **Conch** | Run commands, monitor jobs, search and edit files, inspect images and transfer files across hosts. |
| **SSH** | Run commands and work with remote files using a password or private key. Verify and pin the host key. Durable jobs and `file_transfer` require a different target. |
| **[Local Sandbox](docs/en/sandbox.md)** | Run Linux tools on the phone in a PRoot environment. Choose Alpine, Debian or Ubuntu. Each distribution keeps its own packages and files. |

**Long jobs.** With Local Sandbox or Conch, a foreground wait can expire while the command keeps running. Use the job ID to check output, wait longer or stop the job without running it twice.

**File transfers.** `file_transfer` copies one file of up to **1 GiB** between Local Sandbox and Conch, between Conch hosts or within one target. It keeps the source and verifies SHA-256 before publishing the destination. The model receives a receipt without the file bytes. Viewing the image is a separate tool call.

## Phone Use

**Phone Use needs the F-Droid build of the app.** The Google Play build excludes it.

Open **Settings → Tools → Phone Use**. Choose Accessibility, Shizuku or Root Access, grant the required permissions and set an app allowlist or blocklist. The agent reads the screen as a short list, does several steps in one go, such as opening an app, picking a contact and sending a text, and can also use screenshots and exact positions. You can limit how many recent screenshots the model receives and stop control from the phone.
With Shizuku, **Background Screen** runs apps on a separate virtual display. For example, ask the agent to check a delivery status in a shopping app while you keep reading on the main screen. Tap the floating preview to watch it full screen. On an unfolded phone or a tablet, it is shown beside the chat instead. On other phones, a button on the preview puts it above the chat.

[Setup guide](docs/en/noir-sync.md)

## On-device AI

Choose how you want to run your first model.

| Model source | Setup |
| --- | --- |
| API key or account | Open **Settings → Providers**. Enter a key or sign in. Under **Models**, sync the list or add a model manually, then enable it. |
| Your own server | Connect to Ollama or add a custom endpoint using the OpenAI, Anthropic or Google protocol. Use an address the phone can reach. On Android, `localhost` points to the phone. |
| On this phone | Choose **Recommended Models** during setup or import a GGUF under **Settings → Providers → Local**. For vision, add the matching `mmproj` if the model supports it. No cloud key is required for local inference. |

**Built-in connections** include OpenAI, Anthropic, Google Gemini, DeepSeek, Qwen (DashScope), Groq, OpenRouter, OpenCode Go, Chutes, Featherless and Ollama. Account sign-in is available for ChatGPT, DeepSeek and OpenCode. You can keep multiple keys, assign model aliases and adjust generation or reasoning settings where supported.

**On-device inference** uses llama.cpp with optional hardware acceleration. Check download size, license and source before downloading. Pause or resume model downloads, tune inference threads and KV cache precision, and set an idle unload time. Low Context Mode reduces tool overhead to Shell and Web Search, subject to their individual switches.

Pick a model in the chat bar and send a message. You can also share content from another app or select text and choose **Ask NOIR**.

[Getting started](docs/en/getting-started.md) · [Providers](docs/en/provider.md) · [Local models](docs/en/local-model.md)

## Conversations and context

- **Explore alternatives.** Edit an earlier message or regenerate a reply to create a branch. Switch between alternatives or fork a separate chat from any message. Queue another prompt while a response streams.
- **Find a turn.** Search your history or pin a chat. Use **More → Message Navigation** to jump to either side of a conversation, or open a long message in the searchable reader.
- **See what fits.** The chat bar estimates context usage, including instructions, tools and attachments. Choose a budget from 4K to 1M tokens and optionally dim messages outside it. Enter the limit of a provider or model once, and the budget follows when you switch models.
- **Keep a long thread going.** Run [Context Compact](docs/en/context.md) manually or automatically. Choose the summary model, prompt and number of recent messages to keep verbatim. The original history stays available.
- **Share a chat.** [Group chats](docs/en/group-chats.md) bring several people and their own AIs together, hosted on a phone or a NOIR server, with every tool use approved by its owner.
- **Reuse instructions.** Edit system prompt templates with variable chips or plain text. Choose separate models for tasks such as title generation and image transcription.

## Agent tools

Choose which tool groups a conversation can use. The model can call tools over several turns, and you can inspect the calls and their results in the chat. Tool support depends on the selected model and endpoint.

| Capability | What you can do |
| --- | --- |
| **Plan and interaction** | Track a Goal and Todo list across branches. Let the model ask a question and either wait for your answer or continue with other work. |
| **Subagents** | Delegate a task to an isolated conversation with a model you allow. Follow its progress, send another instruction, collect the result or stop it. Set limits on concurrent and total subagents. |
| **[Memory](docs/en/memory.md) and [Skills](docs/en/skills.md)** | Put persistent context in Active Memory. Keep detailed notes in named memories and procedures in Markdown skills. With access enabled, the model can browse names and descriptions and read files on demand. |
| **[Conversation search](docs/en/search.md)** | Search past chats by keyword or meaning. Choose separate methods for your own searches and the model's. Semantic search uses [local or remote embeddings](docs/en/embedding.md). |
| **[Web search](docs/en/web-search.md)** | Search with DuckDuckGo, Brave, Kagi, Serper, Tavily, Exa or SearXNG. Fetch page text and follow source citations in replies. |
| **[Model Context Protocol](docs/en/mcp.md)** | Connect Streamable HTTP or legacy SSE servers with custom headers. Control access per server and tool. The model can discover tools as needed. |
| **[Tasks and Loops](docs/en/automation.md)** | Save a prompt to run manually, once or on a recurring schedule, including cron. Use a Loop to revisit the same conversation at an interval with a cycle limit. Android power settings can delay background runs. |
| **[Foldables and tablets](docs/en/appearance.md#foldables-and-tablets)** | Open two chats or a file side by side, stand the phone on a table and talk to a face, or answer from the front screen of a flip. |

## Optional desktop companions

Two feature families were inherited from the Agora desktop ecosystem. Both are
optional, both work without a NOIR server, and neither is required for anything
above.

- **Shell and file access.** Open **Settings → Shell**. Targets include Conch hosts,
  SSH hosts (password or key, with host-key pinning) and the phone's own PRoot
  sandbox ([Local Sandbox](docs/en/sandbox.md): Alpine, Debian or Ubuntu). Foreground
  waits can expire while a command keeps running — use the job ID to read output,
  wait longer or stop it. `file_transfer` copies one file of up to **1 GiB** between
  targets and verifies SHA-256 before publishing the destination; the model receives
  a receipt without the file bytes.
- **Phone Use and remote coding sessions.** **Phone Use** (F-Droid build only;
  Accessibility, Shizuku or Root) lets the agent operate allowed Android apps,
  including a separate Shizuku virtual display. **Remote** follows Codex and Claude
  Code sessions from a Windows PC running [Filo](https://github.com/newo-ether/filo):
  add the device URL and token, choose a source, follow and steer where the native
  client allows it. Pairing a PC does not grant shell access or control of a
  coding session; each target grants what it grants.

## Voice and media

**Voice Chat** combines speech recognition and read-aloud. Interrupt a spoken reply to take the next turn, or use dictation and playback separately. Choose Android speech services, remote APIs or downloaded ONNX models for offline speech. With live vision enabled, a camera or screen frame can accompany your spoken turn.

**[Translator](docs/en/translator.md)** lets two people talk in different languages, on the phone or with a service.

**[Meetings](docs/en/meetings.md)** records a meeting or takes in an old recording and writes down who said what. On the phone, with an online service or with your own server.

**[Phone assistant](docs/en/assistant.md)** opens NOIR over any app with the assistant button or gesture. It calls and messages people, starts navigation, sets alarms, timers and calendar events, opens apps, and can look at the screen when you ask.

**Attachments** let you send images, select [PDF pages](docs/en/pdf-import.md) or send a video, whole with its sound or as snapshots. Use [image transcription](docs/en/transcription.md) to provide text descriptions to a model without vision. Configure [image generation and editing](docs/en/image-generation.md) separately with a compatible OpenAI or Gemini endpoint.

**Replies** can include Markdown, LaTeX, code, citations and playable media. Open an interactive HTML preview in the chat, including a page saved in Local Sandbox or on a Conch host. Adjust themes, fonts, haptics, language and how reasoning and tool activity appear.

## Browser access

**WebUI** lets you use the phone's running NOIR instance from a browser. Set a password, enable HTTPS and verify the certificate fingerprint. A signed-in browser can read chats and submit requests without creating a separate synced copy.

## Data and privacy

NOIR stores chat history locally and sends model requests directly to the provider you choose. NOIR does not relay completions or run general analytics. A local chat model can still use network services if you enable them.

- **Review what leaves the device.** Requests may include history, memories, attachments, screenshots and tool results. Remote embedding and speech services receive the text or audio they process. Review proxy bypass rules for local services.
- **Limit access.** Shell commands run with the target account's permissions. A Conch API key enables application-layer encryption. Without one, Conch sends plain JSON and relies on HTTPS for confidentiality. Use WebUI only on trusted networks.
- **Back up deliberately.** [Import or export](docs/en/import-export.md) selected data in `.agora` ZIP archives, schedule backups that reuse unchanged data, or import Kai, Kate (Alexandria), ChatGPT and Claude histories. A password can protect them; without one, everything in the archive can be read. Android normally protects secret settings with Keystore-backed AES-GCM, but legacy values and an encryption-failure fallback can leave plaintext in DataStore.

Inspect request and token activity in **Settings → Usage**, and set optional daily and monthly spending limits there. Update checks can contact external services. Crash reports are sent only when you submit them. See [Privacy & Security](docs/en/privacy.md) and the [Privacy Policy](PRIVACY.md).

## Build from source

NOIR uses Kotlin and Jetpack Compose with Room, DataStore and native Android components. Clone with submodules. The [CI workflow](.github/workflows/build.yml) uses JDK 21, Android SDK 36 and NDK `28.2.13676358`. For the F-Droid release build on Linux, set `ANDROID_HOME` to your SDK and follow the workflow's native build steps before Gradle.

```sh
git clone --recurse-submodules <address of this repository> noir-android
cd noir-android
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"
bash .github/build-sherpa-aar.sh
bash build-proot.sh
bash gradlew assembleFdroidRelease
```

The APK goes under `app/build/outputs/apk/fdroid/release/`. Without a release keystore in `local.properties`, Gradle signs the build with the debug key.

## Contributing and license

**NOIR Android is a modified version of [Agora](https://github.com/newo-ether/Agora) by Newo Ether, changed by K80-DEV since 2026.** It is not an official Agora release and is not endorsed by its author. The commit history lists the changes and their dates.

Contributions are welcome through issues and pull requests. By submitting a pull request you agree that your contribution is licensed under the license in effect when it is merged.

**NOIR Android: Copyright (c) 2026 K80-DEV. Licensed under the [GNU General Public License v3.0](LICENSE).**

**Upstream license history (Agora, not NOIR):** Agora v2.2.0 and later are released under the GNU General Public License v3.0, and v2.1.0 and earlier remain available under their [original MIT License](https://github.com/newo-ether/Agora/blob/9fc92fc3518c880158111ae1e9534ed8ffd09c6d/LICENSE). That is a version-based history of the upstream project; NOIR's own license is the GPL-3.0 stated above, and the current project is not offered under a choice of MIT or GPL.

For GPL releases, redistributors must keep the copyright and license notices, state that they changed the files, and make the complete corresponding source available under the same license. The Agora name, logo, and screenshots are not covered by the code license, and modified builds must not imply that they are official or endorsed.

Bundled third-party payloads keep their own licenses. Speech runs with [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) (Apache License 2.0). The voice engine [Phonon](https://github.com/gradium-ai/xn-ptts) by Gradium (MIT or Apache License 2.0) is inside too; its notices are in `app/src/main/assets/licenses/phonon-NOTICE.txt`. NOIR contains no speech models. If you choose to, it downloads the voice separation models pyannote segmentation 3.0 (MIT, © CNRS) and CAM++ from 3D-Speaker (Apache License 2.0), and GTCRN by Rong Xiaobin (MIT) against noise. Push messages use the UnifiedPush connector and Google Tink, both under the Apache License 2.0. The Termux bootstrap and toolchain that NOIR provisions (see `build-proot.sh` and `thirdparty/`) include GPLv3 components, and their corresponding source is available from the upstream projects they come from.

## Acknowledgements

NOIR for Android stands on [Agora](https://github.com/newo-ether/Agora) by
**Newo Ether** — thank you for the foundation, the architecture and the license
that lets this fork say thank you in public. The NOIR name, the sync daemon,
tasks, approvals, push messages and the packaging around them are K80-DEV's work
since 2026. Thank you to everyone who installs beta builds and reports what
breaks — the list of names grows when its owners say so.

[Architecture](ARCHITECTURE.md) · [Development contracts](development/README.md) · [Manual sources](docs/en/) · [Documentation maintenance](development/documentation-maintenance.md)