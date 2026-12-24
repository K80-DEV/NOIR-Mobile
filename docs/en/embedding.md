# Embedding / RAG

Embedding models convert conversation text into vectors used by semantic conversation search. Configure them under **Settings → Conversation Search**.

## Providers and presets

Available presets currently include:

- OpenAI: `text-embedding-3-small`, `text-embedding-3-large`, `text-embedding-ada-002`
- Mistral: `mistral-embed`
- Voyage AI: `voyage-3-large`, `voyage-3-lite`, `voyage-code-3`
- SiliconFlow: `BAAI/bge-m3`, `BAAI/bge-large-en-v1.5`
- Chutes: `Qwen/Qwen3-Embedding-8B-TEE`. Chutes uses another address for embeddings than for chats; NOIR fills it in.
- OpenRouter: OpenAI embedding model routes
- Ollama, a local embedding model, or a custom endpoint

Remote embeddings use the credentials and base URL configured for the selected provider. Text sent for embedding therefore leaves the device for that provider. Local embeddings remain on-device.

On a Pixel, **Models for your Pixel** also appears here and in the speech settings, with `.litertlm` models for search, speech to text and reading aloud. They run on the TPU if there is a file for your chip, otherwise on the CPU.

## Building the search index

NOIR indexes the newest chats first, so that search is soon useful. A remote model gets up to four requests at the same time, and fewer when the provider says it is too much. Local models work one after the other, and the model that search uses goes first.

## RAG controls

- Context range: 4–32 conversation steps, in steps of 4
- Result count: 5–30, in steps of 5
- Similarity threshold: 0–1 (default 0.5)

Changing the embedding model may require existing indexed content to be embedded again before results are complete. See [Conversation Search](search.md) and [Privacy & Security](privacy.md).
