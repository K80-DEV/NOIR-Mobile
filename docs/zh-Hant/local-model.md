# 本機模型 { #local-models }

NOIR 可匯入 GGUF 模型，透過 llama.cpp 在裝置端推理。

## 匯入與使用 { #import }

開啟**設定 → 服務商 → 本機**匯入 GGUF 檔案。NOIR 會把模型複製到應用管理目錄，並可在支援時關聯多模態投影檔案。匯入的模型會自動啟用，可從**設定 → 模型**或聊天模型選擇器使用。

在歡迎頁或新增本機模型時開啟**推薦模型**。點下載圖示開始下載，點進度環暫停。暫停後可點播放圖示繼續，或點 × 刪除未完成的下載。

聊天模型有 Qwen3.5（0.8B、2B、4B）、Gemma 4（E2B IT、E4B IT）和 MiniCPM5（1B、2B）。記憶體有限時可以先試 Qwen3.5 0.8B 或 MiniCPM5 1B。Qwen3.5 和 Gemma 4 預設只下載文字模型。需要圖片輸入時，在下載前勾選 **mmproj**，即可同時下載配套的視覺投影檔案。大小和進度會按兩個檔案合計顯示。

在 Pixel 上，**適用於您 Pixel 的模型** 會展開 `.litertlm` 模型清單，並選用適合您晶片的檔案。Tensor G3 至 G6 有專為 TPU 製作的模型。標有 **GPU / CPU** 的模型使用 CPU，除非您開啟硬體加速。Gemma 4 可以使用工具、查看圖片，並在回答前思考。Qwen3 可以使用工具和思考。Gemma 3 僅限文字。

開啟時，NOIR 還會向 Hugging Face 取得 LiteRT Community 目前的聊天模型清單，只包含無需登入且手機記憶體放得下的模型。NOIR 測試過的模型排在前面。其他模型未經測試，功能取決於模型本身。沒有網路時顯示上次的清單。

**為其他 Pixel 建置** 列出為其他 Tensor 晶片建置的檔案，在你的手機上可能無法執行。

在其他手機上，同一清單名為 **適用於您手機的模型**。標有 **GPU / CPU** 的模型可在任何 64 位元手機上執行。如果此版本能使用您手機的 NPU，專為您的晶片建置的檔案會排在前面。

## 設定與使用 { #configure-and-use }

模型所需記憶體、上下文能力和速度取決於 GGUF 與裝置。大模型或大上下文可能很慢，或在記憶體不足時失敗。

## 硬體加速 { #hardware-acceleration }

在您另行選擇之前，本機 GGUF 模型在 CPU 上執行。**設定 → 硬體加速** 會顯示 NOIR 在這支手機上還能使用哪些處理器：

- **GPU**：配備 Adreno 7xx 或 8xx 的 Snapdragon 手機可用 OpenCL，任何支援 Vulkan 1.2 的手機（如 Pixel、三星或聯發科機型）可用 Vulkan。兩者皆為實驗性功能。在 PowerVR GPU（Pixel 10）上，Vulkan 執行 `Q2_K` 至 `Q6_K` 檔案時答案錯誤，因此 NOIR 用 CPU 執行這些檔案。
- **NPU**：配備 Hexagon v73 或更新版本的 Snapdragon 晶片。實驗性功能，僅包含在使用 Qualcomm Hexagon SDK 製作的版本中。
- **NPU (.litertlm)**：聯發科天璣 8100 至 9500，由專為該晶片建置的 `.litertlm` 模型自動使用。Snapdragon 手機需先在同一頁面的 **Snapdragon NPU** 中匯入 Qualcomm 的程式庫。如果某個模型導致應用程式當機，在速度測試成功之前，NOIR 不會再對該模型使用 NPU。
- **Pixel TPU**：由專為其製作的 `.litertlm` 模型自動使用。其他 `.litertlm` 模型使用 GPU 或 CPU。

**自動** 會在該頁面執行簡短的速度測試。只有在 GPU 或 NPU 比 CPU 至少快 20% 且回答正確時才會使用。

選擇前請執行 **比較速度**。它也會顯示模型的回答：如果內容不通，請繼續使用 CPU。GPU 不一定更快。首次在 GPU 上啟動需要編譯程式，因此較慢。通常 `Q4_0` 檔案效果最佳。

如果無法載入模型，NOIR 會改用 CPU。如果驅動程式導致 App 當機，NOIR 會在下次啟動時改回 CPU。GPU 和 NPU 一律使用 F16 KV 快取。圖片輸入和嵌入仍在 CPU 上執行。

## 刪除 { #delete }

刪除已匯入模型會移除 NOIR 管理的 GGUF 和關聯投影檔案，不會刪除應用目錄之外的無關來源檔案。本機 llama.cpp 推理不依賴 Alpine 沙盒；後者是單獨的 F-Droid 功能。
