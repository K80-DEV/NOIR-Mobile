# Primeiros passos { #getting-started }

NOIR requer Android 8.0 ou posterior. Escolha um provedor hospedado ou um modelo local durante a configuração.

## Instalar { #install }

Baixe o NOIR na [página de lançamentos no GitHub](https://github.com/K80-DEV/noir-mobile/releases). O app inclui um [sandbox Linux](sandbox.md) opcional.

## Configuração inicial { #first-setup }

1. Abra a gaveta da conversa e selecione **Configurações**.
2. Abra **Provedores**. Faça login com **Conta ChatGPT** ou **Conta DeepSeek**, insira credenciais de um provedor de API ou configure um modelo local. Consulte [Modelos locais](local-model.md). O login da conta também está disponível na tela de boas-vindas.
3. Abra **Modelos**, sincronize modelos de provedores e ative os modelos que deseja usar.
4. Retorne a uma conversa e selecione um modelo na barra inferior.
5. Envie uma mensagem.

As solicitações vão diretamente para o terminal configurado para o provedor selecionado. Revise [Provedores de API](provider.md), [Modelos](models.md) e [Privacidade e segurança](privacy.md).

## Construir a partir da origem { #build-from-source }

O projeto atual tem como alvo o Android SDK 36 e usa o fluxo de trabalho do repositório com o JDK 21. O Android Studio e os componentes necessários do Android SDK/NDK devem ser instalados. Siga as instruções do repositório e use os scripts de construção raiz, em vez de assumir uma linha de base SDK/JDK mais antiga.

## Configuração opcional { #optional-setup }

- Configure o contexto e Compact em [Contexto](context.md).
- Ative as ferramentas externas em [Chamadas de ferramentas](tools.md).
- Importe um modelo GGUF em [Modelos locais](local-model.md).
- Configure o idioma e a aparência em [Aparência](appearance.md) e [Idioma](language.md).
