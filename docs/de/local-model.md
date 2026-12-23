# Lokale Modelle { #local-models }

NOIR kann GGUF-Sprachmodelle für die Inferenz von Lama.cpp auf dem Gerät importieren.

## Import { #import }

Öffnen Sie **Einstellungen → Anbieter → Lokal** und importieren Sie eine GGUF-Datei. NOIR kopiert das Modell in den von App verwalteten Speicher; Eine optionale multimodale Projektionsdatei kann bei Unterstützung zugeordnet werden. Importierte Modelle werden automatisch aktiviert und können aus **Einstellungen → Modelle** oder der Chat-Modellauswahl ausgewählt werden.

Wählen Sie **Empfohlene Modelle** im lokalen Modell-Editor oder während der Einrichtung. Tippen Sie auf das Download-Symbol, um zu starten. Tippen Sie auf den Ring, um anzuhalten, und setzen Sie dann das Wiedergabesymbol fort oder entfernen Sie den teilweisen Download mit ×.

Wählen Sie zwischen QWEN3.5 (0.8B, 2B, 4B), Gemma 4 (E2B IT, E4B IT) und MiniCPM5 (1B, 2B). Versuchen Sie auf Geräten mit begrenztem Speicher zuerst QWEN3.5 0.8B oder MiniCPM5 1B. Wählen Sie für Qwen3.5 und Gemma 4 **mmproj** vor dem Download aus, um den passenden Vision-Projektor für die Bildeingabe einzuschließen. Die Größe und der Fortschritt decken dann beide Dateien ab. Lassen Sie es nur für Text deaktivieren.

Auf einem Pixel öffnet **Modelle für dein Pixel** eine Liste mit `.litertlm`-Modellen in der passenden Datei für deinen Chip. Für Tensor G3 bis G6 gibt es Modelle für die TPU. Modelle mit **GPU / CPU** nutzen die CPU, solange du die Hardwarebeschleunigung nicht einschaltest. Gemma 4 kann Werkzeuge nutzen, Bilder sehen und vor der Antwort nachdenken. Qwen3 kann Werkzeuge nutzen und nachdenken. Gemma 3 kann nur Text.

Beim Öffnen fragt NOIR außerdem Hugging Face nach der aktuellen Liste der Chat-Modelle von LiteRT Community, die keine Anmeldung brauchen und in den Speicher deines Telefons passen. Die von NOIR getesteten Modelle stehen oben. Die anderen sind nicht getestet, und was sie können, hängt vom Modell ab. Ohne Verbindung siehst du die letzte Liste.

**Für andere Pixel gebaut** zeigt Dateien für einen anderen Tensor-Chip. Auf deinem funktionieren sie vielleicht nicht.

Auf anderen Handys heißt dieselbe Liste **Modelle für dein Handy**. Modelle mit **GPU / CPU** laufen auf jedem 64-Bit-Handy. Kann dieser Build die NPU deines Handys nutzen, stehen Dateien für genau deinen Chip oben.

## Konfigurieren und verwenden { #configure-and-use }

Modellspezifische Kontext- und Generierungsfähigkeit hängen vom GGUF und dem verfügbaren Gerätespeicher ab. Große Kontextgrößen und -modelle erfordern mehr RAM und können bei eingeschränkten Geräten langsam oder fehlschlagen.

## Hardwarebeschleunigung { #hardware-acceleration }

Lokale GGUF-Modelle laufen auf der CPU, bis du etwas anderes wählst. **Einstellungen → Hardwarebeschleunigung** zeigt, welche weiteren Prozessoren NOIR auf deinem Telefon nutzen kann:

- **GPU**: OpenCL auf Snapdragon-Telefonen mit Adreno 7xx oder 8xx, und Vulkan auf jedem Telefon mit Vulkan 1.2, etwa mit Pixel-, Samsung- oder MediaTek-Chip. Beides ist experimentell. Auf einer PowerVR-GPU (Pixel 10) antwortet Vulkan mit `Q2_K`- bis `Q6_K`-Dateien falsch, daher laufen sie in NOIR auf der CPU.
- **NPU**: Snapdragon-Chips ab Hexagon v73. Experimentell und nur in Builds enthalten, die mit dem Hexagon SDK von Qualcomm erstellt wurden.
- **NPU (.litertlm)**: MediaTek Dimensity 8100 bis 9500. Wird automatisch von `.litertlm`-Modellen genutzt, die für genau diesen Chip gebaut sind. Bei Snapdragon importierst du vorher eine Bibliothek von Qualcomm: **Snapdragon NPU** auf derselben Seite. Stürzt die App dabei ab, nutzt NOIR die NPU für dieses Modell erst wieder nach einem erfolgreichen Tempotest.
- **Pixel TPU**: Wird von dafür gebauten `.litertlm`-Modellen automatisch genutzt. Andere `.litertlm`-Modelle nutzen GPU oder CPU.

**Automatisch** macht auf dieser Seite einen kurzen Tempotest. GPU oder NPU werden nur genutzt, wenn sie mindestens 20 % schneller als die CPU sind und richtig antworten.

Führe vor der Wahl **Tempo vergleichen** aus. Dort siehst du auch die Antwort des Modells: Ist sie unsinnig, bleib bei der CPU. Eine GPU ist nicht immer schneller. Der erste Start auf der GPU dauert länger, weil ihre Programme kompiliert werden. `Q4_0`-Dateien laufen meist am besten.

Lässt sich ein Modell nicht laden, nutzt NOIR die CPU. Bringt der Treiber die App zum Absturz, kehrt NOIR beim nächsten Start zur CPU zurück. GPU und NPU nutzen immer einen F16-KV-Cache. Bildeingabe und Embeddings bleiben auf der CPU.

## Löschen { #delete }

Durch das Löschen eines importierten lokalen Modells werden die verwaltete GGUF von NOIR und die zugehörige Projektionsdatei entfernt. Es löscht keine nicht verwandte Quelldatei außerhalb des verwalteten Speichers von NOIR.

Überprüfen Sie [Modelle](models.md), [Generierungsparameter](generation.md) und [Datenschutz und Sicherheit](privacy.md). Nur die F-Droid-Version enthält die separate Alpen-Sandbox. Sie brauchen es nicht, um Modelle mit llama.cpp auszuführen.
