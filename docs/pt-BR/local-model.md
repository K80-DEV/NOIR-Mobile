# Modelos locais { #local-models }

O NOIR pode importar modelos de linguagem GGUF para inferências Llama.cpp no dispositivo.

## Importar { #import }

Abra **Configurações → Provedores → Local** e importe um arquivo GGUF. NOIR copia o modelo para o armazenamento gerenciado por aplicativos; Um arquivo de projeção multimodal opcional pode ser associado quando suportado. Os modelos importados são ativados automaticamente e podem ser selecionados de **Configurações → Modelos** ou do seletor de modelos de bate-papo.

Escolha **Modelos recomendados** no editor de modelo local ou durante a configuração. Toque no ícone de download para começar. Toque no anel para pausar, em seguida, retome com o ícone Reproduzir ou remova o download parcial com ×.

Escolha entre Qwen3.5 (0.8B, 2B, 4B), Gemma 4 (E2B IT, E4B IT) e MiniCPM5 (1B, 2B). Em dispositivos com memória limitada, tente primeiro QWEN3.5 0.8B ou MiniCPM5 1B. Para Qwen3.5 e Gemma 4, selecione **mmproj** antes de fazer o download para incluir o projetor de visão correspondente para a entrada de imagem. O tamanho e o progresso cobrem ambos os arquivos. Deixe-o desmarcado apenas para texto.

Em um Pixel, **Modelos para o seu Pixel** abre uma lista de modelos `.litertlm` com o arquivo certo para o seu chip. Do Tensor G3 ao G6 há modelos criados para a TPU. Os marcados **GPU / CPU** usam a CPU, a menos que você ative a aceleração por hardware. O Gemma 4 pode usar ferramentas, ver imagens e pensar antes de responder. O Qwen3 pode usar ferramentas e pensar. O Gemma 3 é só texto.

Ao abrir, o NOIR também pede ao Hugging Face a lista atual de modelos de chat da LiteRT Community que não exigem login e cabem na memória do telefone. Os testados pelo NOIR aparecem primeiro. Os outros não foram testados, e o que fazem depende do modelo. Sem conexão, você vê a última lista.

**Feitos para outros Pixels** mostra arquivos para outro chip Tensor. Eles podem não funcionar no seu.

Em outros celulares, a mesma lista se chama **Modelos para o seu celular**. Modelos marcados como **GPU / CPU** funcionam em qualquer celular de 64 bits. Se esta versão puder usar a NPU do seu celular, os arquivos feitos para o seu chip aparecem primeiro.

## Configure e use { #configure-and-use }

O contexto específico do modelo e a capacidade de geração dependem do GGUF e da memória disponível do dispositivo. Grandes tamanhos e modelos de contexto exigem mais RAM e podem ser lentos ou falhar em dispositivos restritos.

## Aceleração por hardware { #hardware-acceleration }

Os modelos GGUF locais são executados na CPU até você escolher outra opção. **Configurações → Aceleração por hardware** mostra quais outros processadores o NOIR pode usar no seu telefone:

- **GPU**: OpenCL em telefones Snapdragon com Adreno 7xx ou 8xx, e Vulkan em qualquer telefone com Vulkan 1.2, como Pixel, Samsung ou MediaTek. Ambos são experimentais. Em uma GPU PowerVR (Pixel 10), o Vulkan dá respostas erradas com arquivos `Q2_K` a `Q6_K`, então o NOIR os executa na CPU.
- **NPU**: chips Snapdragon com Hexagon v73 ou mais recente. Experimental e presente apenas em compilações feitas com o Hexagon SDK da Qualcomm.
- **NPU (.litertlm)**: MediaTek Dimensity 8100 a 9500. Usada automaticamente por modelos `.litertlm` feitos para esse chip exato. No Snapdragon, primeiro importe uma biblioteca da Qualcomm em **Snapdragon NPU**, na mesma página. Se um modelo fechar o app, o NOIR deixa de usar a NPU com ele até que um teste de velocidade funcione.
- **Pixel TPU**: Usado automaticamente por modelos `.litertlm` criados para ele. Os demais usam a GPU ou a CPU.

**Automático** faz um breve teste de velocidade nessa página. Usa a GPU ou a NPU somente se for pelo menos 20% mais rápida que a CPU e responder corretamente.

Execute **Comparar velocidade** antes de escolher. A resposta do modelo também aparece: se não fizer sentido, fique na CPU. Uma GPU nem sempre é mais rápida. O primeiro início na GPU demora mais porque os programas dela são compilados. Arquivos `Q4_0` costumam funcionar melhor.

Se um modelo não puder ser carregado, o NOIR usa a CPU. Se o driver derrubar o aplicativo, o NOIR volta para a CPU no próximo início. A GPU e a NPU sempre usam um cache KV F16. Entrada de imagem e embeddings continuam na CPU.

## Excluir { #delete }

A exclusão de um modelo local importado remove o GGUF gerenciado e o arquivo de projeção associado da NOIR. Ele não exclui um arquivo de origem não relacionado fora do armazenamento gerenciado do NOIR.

Revise [Modelos](models.md), [Parâmetros de geração](generation.md) e [Privacidade e segurança](privacy.md). Somente a versão F-Droid inclui a caixa de areia Alpine separada. Você não precisa dele para executar modelos com lhama.cpp.
