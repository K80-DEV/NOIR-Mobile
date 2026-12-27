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

## Ask User

Interaction settings control whether the model can ask you a question. Blocking questions wait for your answer for five minutes by default. The Timeout slider has seven presets: 1, 2, 5, 10, 15, 30, and 60 minutes, and saves when you release it. A question set shares one timeout. When it expires, submitted answers are kept and the other questions return unanswered. Non-blocking questions remain available while the model continues working. Changes apply to new generations.

## Long results and several tools at once

- Web searches and pages that the model asks for in one step are opened at the same time, up to six. If an address needs your answer first, NOIR asks about one after the other. Everything that can change something still runs in order.
- A long result from a terminal, an MCP server or a connection reaches the model with its beginning and end, 24,000 characters in all. The model can open the rest with `read_more` until the app is closed or newer long results have replaced it. In the chat you still see up to 100,000 characters.
- Terminal output goes to the model without colors, old states of progress bars, and lines that repeat many times.
- Files come in parts of up to 40,000 characters, and each part says where the next one starts.
- If the model names a tool that does not exist, it is told which one it may have meant.

## Permissions and defaults

Web search, active memory, saved memory, past-conversation access, and the global shell permission are enabled by default. Shell calls still require a configured device, and its confirmation policy remains authoritative. Automation tools are disabled by default. MCP availability is controlled per server and per tool.

Tool calls and results become part of the conversation protocol and can be sent to the selected model on subsequent passes. External tools receive the arguments needed for their call. Review each server and permission before enabling it.

Image-generation and embedding credentials come from their selected providers; they are not separate universal tool secrets. See [MCP](mcp.md), [Automation](automation.md), [Shell](shell.md), and [Privacy & Security](privacy.md).
