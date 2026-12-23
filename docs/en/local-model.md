# Local Models

NOIR can import GGUF language models for on-device llama.cpp inference.

## Import

Open **Settings → Providers → Local** and import a GGUF file. NOIR copies the model into app-managed storage; an optional multimodal projection file can be associated when supported. Imported models are enabled automatically and can be selected from **Settings → Models** or the chat model picker.

Choose **Recommended Models** in the local model editor or during setup. Tap the download icon to start. Tap the ring to pause, then resume with the play icon or remove the partial download with ×.

Choose from Qwen3.5 (0.8B, 2B, 4B), Gemma 4 (E2B IT, E4B IT) and MiniCPM5 (1B, 2B). On devices with limited memory, try Qwen3.5 0.8B or MiniCPM5 1B first. For Qwen3.5 and Gemma 4, select **mmproj** before downloading to include the matching vision projector for image input. The size and progress then cover both files. Leave it unchecked for text only.

On a Pixel, **Models for your Pixel** opens a list of `.litertlm` models and picks the file for your chip. Tensor G3 to G6 get models built for the TPU. Models marked **GPU / CPU** use the CPU unless you turn on hardware acceleration. Gemma 4 can use tools, see images and think before it answers. Qwen3 can use tools and think. Gemma 3 is text only.

Opening it also asks Hugging Face for the current list of chat models from LiteRT Community that need no sign-in and fit your phone's memory. NOIR shows its own tested picks first. The others are not tested, and what they can do depends on the model. Without a connection you see the last list.

**Made for other Pixels** lists files built for another Tensor chip. They might not work on yours.

## Configure and use

Model-specific context and generation capability depend on the GGUF and available device memory. Large context sizes and models require more RAM and may be slow or fail on constrained devices.

## Hardware acceleration

Local GGUF models run on the CPU until you choose something else. **Settings → Hardware acceleration** shows which other processors NOIR can use on your phone:

- **GPU**: OpenCL on Snapdragon phones with an Adreno 7xx or 8xx GPU, and Vulkan on any phone that supports Vulkan 1.2, such as Pixel, Samsung or MediaTek phones. Both are experimental. On a PowerVR GPU (Pixel 10), Vulkan gives wrong answers with `Q2_K` to `Q6_K` files, so NOIR runs those on the CPU.
- **NPU**: Snapdragon chips with Hexagon v73 or newer. This is experimental and only present in builds made with Qualcomm's Hexagon SDK.
- **Pixel TPU**: Used automatically by `.litertlm` models built for it. Other `.litertlm` models use the GPU or CPU.

**Automatic** runs a short speed test on that page. It uses a GPU or NPU only if it is at least 20% faster than the CPU and answers correctly.

Run **Compare speed** before you choose. It also shows what the model answered: if the answer is nonsense, stay on the CPU. A GPU is not always faster than the CPU. The first start on the GPU takes longer because its programs have to be compiled. `Q4_0` files usually run best.

If a model cannot be loaded, NOIR uses the CPU instead. If the driver crashes the app, NOIR goes back to the CPU at the next start. The GPU and NPU always use an F16 KV cache, whatever is set under **Local**. Image input and embeddings stay on the CPU.

### Building with NPU support

The Hexagon SDK's own files are marked confidential and proprietary by Qualcomm. NOIR is licensed under the GPL, so published builds leave the NPU out. For a build that stays on your own phone, install the Hexagon SDK and CMake 3.22.2 or newer from the Android SDK Manager, and pass the SDK's folder to Gradle: `-PhexagonSdk=/opt/hexagon/6.7.0.0`. Check the SDK's license before you give such a build to anyone else.

## Delete

Deleting an imported local model removes NOIR's managed GGUF and associated projection file. It does not delete an unrelated source file outside NOIR's managed storage.

Review [Models](models.md), [Generation](generation.md), and [Privacy & Security](privacy.md). Local llama.cpp inference runs independently of the optional Linux sandbox.
