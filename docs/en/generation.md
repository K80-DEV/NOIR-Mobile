# Generation

Open **Settings → Generation** to configure default request parameters. Conversation-specific overrides may replace these values.

## Common parameters

- Temperature controls randomness.
- Top P limits cumulative probability mass.
- Top K limits candidate tokens where supported.
- Maximum output tokens caps the generated response. The slider goes up to 1M, and **Own number…** takes any other value. A model may allow less. For Claude models NOIR lowers the value by itself; other providers may refuse the request.
- Frequency and presence penalties discourage repetition where supported.

NOIR sends only parameters supported by the selected provider protocol.

## Thinking

Enable a thinking budget and choose either a token budget or a supported reasoning level: **Minimal**, **Low**, **Medium**, **High**, **xHigh**, or **Max**. Provider and model support varies; unsupported controls may be ignored or translated by that provider adapter.

## OpenAI-compatible service tier

For compatible endpoints, the service tier can be **Off**, **Auto**, **Default**, **Flex**, or **Fast**. Availability, latency, and billing are controlled by the provider.

## Image quality
Image Quality applies to new images NOIR prepares for model input, including attachments, tool
images, generated images, Phone screenshots, PDF pages and video frames. Choose Light
(1024 px / JPEG 75), Balanced (2048 px / JPEG 80, default), High (4096 px / JPEG 95), or Custom.
Custom supports a longest edge of 128 to 8192 px and JPEG quality from 1 to 100. Settings save
immediately; custom values remain available when switching presets. Images with transparency
use PNG. Existing raster images are never enlarged.

Changing quality affects subsequent processing. Completed attachments, history and queued or
retried requests keep their existing image bytes. PDF and video batches keep the quality selected
when processing starts. Remote-session images preserve their original received bytes.

## Related settings

Context budgeting and Compact are configured separately under [Context](context.md). Automatic titles use [Title Generation](title-generation.md), and image-specific defaults use [Image Generation](image-generation.md).

## Links that the assistant opens

A web page or file can try to make the assistant open an address that has your data in it. After a chat has read
something from outside, the assistant therefore asks before it opens an address that it put together itself.
Addresses from you or from a search open as usual, and so do sites that you name in the chat. Choose **Always open**
to stop the question for one site. The switch and the list of these sites are in **Settings → Interaction → Links**.
The question covers the Web Fetch tool, not MCP tools or shell commands.

## Attachments

Choose separate defaults for photos, videos, PDFs and other files in **Generation → Attachments**.
Long-press a draft thumbnail to change how that item is sent. In WebUI you can also right-click
or press Shift+F10. Tap or left-click to preview.
A video asks each time: [Full video or Snapshots](conversations.md#attachments). To skip the question, choose
**Always full video** or **Always snapshots**. A model that runs on the phone gets snapshots either way. An embedded PDF sends the selected pages as images.
A sandbox link sends the path and file information. Tools can read the entire original, including
unselected pages and audio. If sandbox access changes, resolve any flagged attachments before sending.
Turning off the sandbox preserves your preferences and limits new attachments to supported inline content.

## Answers That Go On by Themselves

With **Settings → Models → Go on by itself**, an answer that reaches the output limit goes on in the same message. The same happens when the AI only says what it will do next and does not do it. NOIR goes on as long as something new comes out, and reminds the AI at most twice in one turn. Every time costs tokens.

## Speed counter

Settings > Generation > Speed can show a line above the input: how many tokens per second the model reads (prefill) and writes (decode) on average, and what share of the input came from the provider's cache, and the time to first token (TTFT). You choose the time it looks back, from 1 minute to 4 hours. Tap the line for details.

Reading counts only new text. Text from the cache needs almost no time, so counting it would show speeds that no model has. Requests with less than 1,000 new tokens are left out of reading, because their wait is mostly the network. Requests whose thinking the provider hides are left out of both, but count for the TTFT. If a provider does not report its cache, the details say that reading may look too fast. The numbers are kept in memory only.
