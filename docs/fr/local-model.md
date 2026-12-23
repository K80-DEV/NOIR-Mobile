# Modèles locaux { #local-models }

NOIR peut importer des modèles de langage GGUF pour l'inférence sur l'appareil lama.cpp.

## Importer { #import }

Ouvrez **Paramètres → Fournisseurs → Local** et importez un fichier GGUF. NOIR copie le modèle dans un stockage géré par l'application ; Un fichier de projection multimodal facultatif peut être associé lorsqu'il est pris en charge. Les modèles importés sont activés automatiquement et peuvent être sélectionnés à partir de **Paramètres → Modèles** ou du sélecteur de modèle de chat.

Choisissez **Modèles recommandés** dans l'éditeur de modèles locaux ou lors de la configuration. Appuyez sur l'icône de téléchargement pour commencer. Appuyez sur la sonnerie pour faire une pause, puis recommencez avec l'icône de lecture ou supprimez le téléchargement partiel avec ×.

Choisissez parmi Qwen3.5 (0.8b, 2b, 4b), Gemma 4 (E2B IT, E4B IT) et MiniCPM5 (1B, 2B). Sur les appareils avec une mémoire limitée, essayez d'abord QWEN3.5 0.8b ou MiniCPM5 1b. Pour QWEN3.5 et Gemma 4, sélectionnez **mmproj** avant de télécharger pour inclure le projecteur de vision correspondant pour l'entrée d'image. La taille et la progression couvrent les deux fichiers. Laissez-le non coché pour le texte uniquement.

Sur un Pixel, **Modèles pour votre Pixel** ouvre une liste de modèles `.litertlm` avec le fichier adapté à votre puce. Les Tensor G3 à G6 ont des modèles conçus pour le TPU. Ceux marqués **GPU / CPU** utilisent le CPU tant que l’accélération matérielle n’est pas activée. Gemma 4 peut utiliser des outils, voir les images et réfléchir avant de répondre. Qwen3 peut utiliser des outils et réfléchir. Gemma 3 est limité au texte.

À l’ouverture, NOIR demande aussi à Hugging Face la liste actuelle des modèles de chat de LiteRT Community qui ne nécessitent pas de connexion à un compte et tiennent dans la mémoire du téléphone. Les modèles testés par NOIR sont affichés en premier. Les autres ne sont pas testés et leurs capacités dépendent du modèle. Hors ligne, la dernière liste est affichée.

**Conçus pour d’autres Pixel** affiche les fichiers destinés à une autre puce Tensor. Ils pourraient ne pas fonctionner sur la vôtre.

Sur les autres téléphones, la même liste s’appelle **Modèles pour votre téléphone**. Les modèles marqués **GPU / CPU** fonctionnent sur tout téléphone 64 bits. Si cette version peut utiliser le NPU de votre téléphone, les fichiers conçus pour votre puce viennent en premier.

## Configurer et utiliser { #configure-and-use }

Le contexte et la capacité de génération spécifiques au modèle dépendent du GGUF et de la mémoire de l'appareil disponible. Les grandes tailles de contexte et les modèles nécessitent plus de RAM et peuvent être lents ou échouer sur les appareils contraints.

## Accélération matérielle { #hardware-acceleration }

Les modèles GGUF locaux tournent sur le CPU tant que vous ne choisissez pas autre chose. **Paramètres → Accélération matérielle** indique les autres processeurs que NOIR peut utiliser sur votre téléphone :

- **GPU** : OpenCL sur les téléphones Snapdragon avec Adreno 7xx ou 8xx, et Vulkan sur tout téléphone compatible Vulkan 1.2, par exemple Pixel, Samsung ou MediaTek. Les deux sont expérimentaux. Sur un GPU PowerVR (Pixel 10), Vulkan répond mal avec les fichiers `Q2_K` à `Q6_K`, donc NOIR les exécute sur le CPU.
- **NPU** : puces Snapdragon avec Hexagon v73 ou plus récent. Expérimental, et présent seulement dans les versions compilées avec le Hexagon SDK de Qualcomm.
- **NPU (.litertlm)** : MediaTek Dimensity 8100 à 9500. Utilisé automatiquement par les modèles `.litertlm` conçus pour cette puce précise. Sur Snapdragon, importez d’abord une bibliothèque de Qualcomm avec **Snapdragon NPU** sur la même page. Si un modèle fait planter l’application, NOIR n’utilise plus le NPU pour lui tant qu’un test de vitesse n’a pas réussi.
- **Pixel TPU**: Utilisé automatiquement par les modèles `.litertlm` conçus pour lui. Les autres utilisent le GPU ou le CPU.

**Automatique** effectue un court test de vitesse sur cette page. Il n’utilise le GPU ou le NPU que s’il est au moins 20 % plus rapide que le CPU et répond correctement.

Lancez **Comparer la vitesse** avant de choisir. La réponse du modèle s'affiche aussi : si elle n'a pas de sens, restez sur le CPU. Un GPU n'est pas toujours plus rapide. Le premier démarrage sur le GPU est plus long, car ses programmes doivent être compilés. Les fichiers `Q4_0` sont en général les plus adaptés.

Si un modèle ne peut pas être chargé, NOIR utilise le CPU. Si le pilote fait planter l'application, NOIR revient au CPU au démarrage suivant. Le GPU et le NPU utilisent toujours un cache KV F16. Les images et les embeddings restent sur le CPU.

## Supprimer { #delete }

La suppression d'un modèle local importé supprime le GGUF géré par NOIR et le fichier de projection associé. Il ne supprime pas un fichier source non lié en dehors du stockage géré de NOIR.

Révisez [Modèles](models.md), [Paramètres de génération](generation.md) et [Confidentialité et sécurité](privacy.md). Seule la version F-Droid inclut le bac à sable Alpine séparé. Vous n'en avez pas besoin pour exécuter des modèles avec lama.cpp.
