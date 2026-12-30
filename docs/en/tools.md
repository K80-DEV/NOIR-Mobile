# Agentic Tools

NOIR can let a model call tools across multiple generation passes.

## Available capabilities

Depending on settings, build, and provider support, tools include:

- web search
- image generation
- active and saved memory
- past-conversation search
- MCP servers
- your [connections](connections.md), such as GitHub, Google, Microsoft 365, mail, Home Assistant, Nextcloud and OPNsense
- Tasks and Loops automation
- remote Conch/SSH commands, durable job management, file operations, and `file_view_image`
- the local Linux sandbox (Alpine, Debian, or Ubuntu)

## Phone Use

The model reads the screen as a short list of what is on it, and does several steps in one call, such as opening an app, tapping a contact, typing and sending. It names things by their words. NOIR finds them, waits until the screen is ready, scrolls if needed, and stops at the first step that does not work. The older tools for single taps and exact positions are still there for games, maps and drawings.

In Settings → Tools → Phone Use, **Max Screenshots** defaults to 1. The slider offers 1 to 16 images, with **Unlimited** to the right of 16. A numeric limit sends only the most recent images from built-in phone tools; Unlimited removes that count limit. Changes apply to new generations. Neither option deletes screenshots from the conversation or affects user attachments, generated images, or images from other tools.

### Shizuku and Shevery

[Shizuku](https://shizuku.rikka.app/) and [Shevery](https://github.com/HmnDev-Tech/shevery) are free apps that let NOIR do what Android otherwise allows only to a computer: use apps on a hidden screen, or install updates without a question. You need only one. Shizuku is the original and the simple choice. Shevery was made from it, has more features and can start by itself after a restart. NOIR connects to each of them directly.

**Settings → Tools → Phone Use → Shizuku and Shevery** explains the difference and opens the download pages. It also appears when you choose this way and neither app is installed. There you can:

- let NOIR start Shevery when it is needed, with the token from Shevery's Settings → Automation → Connectors
- open Shevery's list of accessibility services, where the lock next to NOIR stops Android from turning it off
- let your AI help with the setup. It taps through it with phone control, and you give the last permission yourself

With Shevery, your AI can also write a **module** when you ask for one. NOIR's own question first follows the setting for shell commands and can be turned off with it. Shevery then shows the module and asks before it installs it. NOIR cannot turn that off.

## Ask User

Interaction settings control whether the model can ask you a question. Blocking questions wait for your answer for five minutes by default. The Timeout slider has seven presets: 1, 2, 5, 10, 15, 30, and 60 minutes, and saves when you release it. A question set shares one timeout. When it expires, submitted answers are kept and the other questions return unanswered. Non-blocking questions remain available while the model continues working. Changes apply to new generations.

## Long results and several tools at once

- Whatever only looks something up runs at the same time, up to six at once: the web, your calendar, mail and files, memories, earlier chats, and files on a device. Everything that can change or send something still runs in order, and so does everything you want to be asked about.
- Such a lookup already begins while the model is still writing what else it wants.
- The model waits for a slow lookup until it is done. That is the switch **Wait until it's done** in Settings, Shell.
- With the switch off, the others do not wait for a slow one. The model goes on, waits for it later, or answers and tells you what is missing. In that case the result comes to the chat by itself, and the model adds what it could not say before. This works for up to ten minutes and as long as NOIR is not closed. **Stop** ends it.
- With the switch off, how long NOIR waits first follows from how fast your model reads and writes at that moment. A slow model would lose more time with an extra step than by waiting.
- Small mistakes of a model are repaired instead of refused, for example a number that was written as text, or `file_path` where the tool says `path`. Nothing is guessed: if it is not clear, the model gets told what is missing.
- A model that repeats a call and gets the same result three times is told so.
- A long result from a terminal, an MCP server or a connection reaches the model with its beginning and end, 24,000 characters in all. The model can open the rest with `read_more` until the app is closed or newer long results have replaced it. In the chat you still see up to 100,000 characters.
- Terminal output goes to the model without colors, old states of progress bars, and lines that repeat many times.
- Files come in parts of up to 40,000 characters, and each part says where the next one starts.
- If the model names a tool that does not exist, it is told which one it may have meant.

## Permissions and defaults

Web search, active memory, saved memory, past-conversation access, and the global shell permission are enabled by default. Shell calls still require a configured device, and its confirmation policy remains authoritative. Automation tools are disabled by default. MCP availability is controlled per server and per tool.

Tool calls and results become part of the conversation protocol and can be sent to the selected model on subsequent passes. External tools receive the arguments needed for their call. Review each server and permission before enabling it.

Image-generation and embedding credentials come from their selected providers; they are not separate universal tool secrets. See [MCP](mcp.md), [Automation](automation.md), [Shell](shell.md), and [Privacy & Security](privacy.md).
