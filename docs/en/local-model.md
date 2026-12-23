# Local Models

NOIR can import GGUF language models for on-device llama.cpp inference.

## Import

Open **Settings → Providers → Local** and import a GGUF file. NOIR copies the model into app-managed storage; an optional multimodal projection file can be associated when supported. Imported models are enabled automatically and can be selected from **Settings → Models** or the chat model picker.

Choose **Recommended Models** in the local model editor or during setup. Tap the download icon to start. Tap the ring to pause, then resume with the play icon or remove the partial download with ×.

Choose from Qwen3.5 (0.8B, 2B, 4B), Gemma 4 (E2B IT, E4B IT) and MiniCPM5 (1B, 2B). On devices with limited memory, try Qwen3.5 0.8B or MiniCPM5 1B first. For Qwen3.5 and Gemma 4, select **mmproj** before downloading to include the matching vision projector for image input. The size and progress then cover both files. Leave it unchecked for text only.

On a Pixel, **Models for your Pixel** opens a list of `.litertlm` models and picks the file for your chip. Tensor G3 to G6 get models built for the TPU. Models marked **GPU / CPU** use the CPU unless you turn on hardware acceleration. Gemma 4 can use tools, see images and think before it answers. Qwen3 can use tools and think. Gemma 3 is text only.

Opening it also asks Hugging Face for the current list of chat models from LiteRT Community that need no sign-in and fit your phone's memory. NOIR shows its own tested picks first. The others are not tested, and what they can do depends on the model. Without a connection you see the last list.

**Made for other Pixels** lists files built for another Tensor chip. They might not work on yours.

On other phones the same list is called **Models for your phone**. Models marked **GPU / CPU** work on any 64-bit phone. If this build of NOIR can use your phone's NPU, files built for exactly your chip come first.

## Configure and use

Model-specific context and generation capability depend on the GGUF and available device memory. Large context sizes and models require more RAM and may be slow or fail on constrained devices.

## Hardware acceleration

Local GGUF models run on the CPU until you choose something else. **Settings → Hardware acceleration** shows which other processors NOIR can use on your phone:

- **GPU**: OpenCL on Snapdragon phones with an Adreno 7xx or 8xx GPU, and Vulkan on any phone that supports Vulkan 1.2, such as Pixel, Samsung or MediaTek phones. Both are experimental. On a PowerVR GPU (Pixel 10), Vulkan gives wrong answers with `Q2_K` to `Q6_K` files, so NOIR runs those on the CPU.
- **NPU**: Snapdragon chips with Hexagon v73 or newer. This is experimental and only present in builds made with Qualcomm's Hexagon SDK.
- **NPU (.litertlm)**: MediaTek Dimensity 8100 to 9500, used automatically by `.litertlm` models built for exactly that chip. On Snapdragon you first import a library from Qualcomm, see below. If a model crashes the app there, NOIR stops using the NPU for that model until a speed test works.
- **Pixel TPU**: Used automatically by `.litertlm` models built for it. Other `.litertlm` models use the GPU or CPU.

**Automatic** runs a short speed test on that page. It uses a GPU or NPU only if it is at least 20% faster than the CPU and answers correctly.

Run **Compare speed** before you choose. It also shows what the model answered: if the answer is nonsense, stay on the CPU. A GPU is not always faster than the CPU. The first start on the GPU takes longer because its programs have to be compiled. `Q4_0` files usually run best.

If a model cannot be loaded, NOIR uses the CPU instead. If the driver crashes the app, NOIR goes back to the CPU at the next start. The GPU and NPU always use an F16 KV cache, whatever is set under **Local**. Image input and embeddings stay on the CPU.

### Which phones

Hardware support depends on the chip. A chip can work on phones that no longer get updates. This covers phones that still get security updates, or got the last one within the past year (December 2026):

| Chip | Phones, for example | GPU | NPU |
| --- | --- | --- | --- |
| Snapdragon 8 Elite Gen 5 | Galaxy S26 Ultra, Galaxy Z Fold8 | OpenCL, Vulkan | With an import |
| Snapdragon 8 Gen 5 | Motorola Razr Fold | OpenCL, Vulkan | With an import |
| Snapdragon 8 Elite | Razr Ultra 2025 and 2026, Galaxy S25, Galaxy Z Fold7 | OpenCL, Vulkan | With an import |
| Snapdragon 8 Gen 3, 8 Gen 2 | Galaxy S24 Ultra, S23, Z Fold5, Z Fold6 | OpenCL, Vulkan | With an import |
| Snapdragon 8s Gen 3 | Razr+ 2024, 2025 and 2026 | OpenCL, Vulkan | No ready-made models. GGUF in a private build |
| Snapdragon 8+ Gen 1, 8 Gen 1 | Razr+ 2023, Galaxy S22, Z Fold4 | OpenCL, Vulkan | No |
| Snapdragon 7 Gen 1, 888 | Razr 2023, Galaxy S21, Z Fold3 | Vulkan | No |
| Snapdragon 6 Gen 1 | Moto G Stylus 5G 2023 | OpenCL, Vulkan | No ready-made models. GGUF in a private build |
| Dimensity 9500, 9400 | Phones with these chips from Vivo, Oppo and others | Vulkan | Yes, a few models |
| Dimensity 7300X, 7400X, 7450X | Razr 2024, 2025 and 2026 | Vulkan | No |
| Exynos 2100 to 2600 | Galaxy S21 to S26 and Z Flip in some countries | Vulkan | No. Google offers no ready library for it |
| Tensor G3 to G6 | Pixel 8 and newer | Vulkan | TPU, see above |

The GPU column is for GGUF models. `.litertlm` models use the GPU through OpenCL if the phone's maker allows apps to reach it. Nobody has tried most of these phones with NOIR, so run the speed test first.

### Snapdragon NPU

Qualcomm's library for `.litertlm` models is not open source, so it is not part of NOIR. You can add it yourself:

1. Open **Settings → Hardware acceleration → Snapdragon NPU**.
2. Read Qualcomm's license and accept it. It is written for app developers, and it is unclear whether it covers personal use.
3. Tap **Download**. Your browser gets the file (84 MB) from Qualcomm's official release on Maven Central.
4. Tap **Import file** and pick it. NOIR keeps the 50 MB or so that your chip needs. You can delete the download.

NOIR recognizes the exact file from Qualcomm. It warns you about any other file, but still lets you import it. **Such a file runs inside NOIR and could read your chats and keys, so only use one you trust.** The library stays when you update NOIR. If you replace it while a model is loaded, restart NOIR. **Remove** deletes it.

Ready-made chat models exist mainly for the Snapdragon 8 Elite Gen 5. For the 8 Elite, 8 Gen 3 and 8 Gen 2 there are only a few, mostly for search.

### Building with NPU support

The Hexagon SDK's own files are marked confidential and proprietary by Qualcomm. NOIR is licensed under the GPL, so published builds leave the NPU out. For a build that stays on your own phone, install the Hexagon SDK and CMake 3.22.2 or newer from the Android SDK Manager, and pass the SDK's folder to Gradle: `-PhexagonSdk=/opt/hexagon/6.7.0.0`. Check the SDK's license before you give such a build to anyone else.

## Delete

Deleting an imported local model removes NOIR's managed GGUF and associated projection file. It does not delete an unrelated source file outside NOIR's managed storage.

Review [Models](models.md), [Generation](generation.md), and [Privacy & Security](privacy.md). Local llama.cpp inference runs independently of the optional Linux sandbox.
