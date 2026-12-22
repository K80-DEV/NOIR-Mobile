# Modelos locales { #local-models }

NOIR puede importar modelos de lenguaje GGUF para la inferencia de llama.cpp en el dispositivo.

## Importar { #import }

Abra **Ajustes → Proveedores → Local** e importe un archivo GGUF. NOIR copia el modelo en el almacenamiento administrado por aplicaciones; Se puede asociar un archivo de proyección multimodal opcional cuando se admite. Los modelos importados se habilitan automáticamente y se pueden seleccionar desde **Ajustes → Modelos** o el selector de modelos de chat.

Elija **Modelos recomendados** en el Editor de modelos local o durante la configuración. Toque el icono de descarga para comenzar. Toque el timbre para hacer una pausa, luego reanuda con el icono de reproducción o elimine la descarga parcial con ×.

Elija entre QWEN3.5 (0.8B, 2B, 4B), Gemma 4 (E2B IT, E4B IT) y MiniCPM5 (1B, 2B). En dispositivos con memoria limitada, pruebe primero QWEN3.5 0.8B o MiniCPM5 1B. Para QWEN3.5 y Gemma 4, seleccione **mmproj** antes de descargar para incluir el proyector de visión coincidente para la entrada de imagen. El tamaño y el progreso luego cubren ambos archivos. Déjalo sin marcar solo para texto.

## Configurar y usar { #configure-and-use }

La capacidad de generación y contexto específico del modelo depende de la GGUF y la memoria del dispositivo disponible. Los grandes tamaños y modelos de contexto requieren más RAM y pueden ser lentos o fallar en dispositivos restringidos.

## Aceleración por hardware { #hardware-acceleration }

Los modelos GGUF locales se ejecutan en la CPU hasta que elijas otra cosa. **Ajustes → Aceleración por hardware** muestra qué otros procesadores puede usar NOIR en tu teléfono:

- **GPU**: OpenCL en teléfonos Snapdragon con Adreno 7xx u 8xx, y Vulkan en cualquier teléfono con Vulkan 1.2, como los de Pixel, Samsung o MediaTek. Ambos son experimentales.
- **NPU**: chips Snapdragon con Hexagon v73 o posterior. Es experimental y solo está en compilaciones hechas con el Hexagon SDK de Qualcomm.
- **Pixel TPU**: Lo usan automáticamente los modelos `.litertlm` creados para él. Los demás usan la GPU o la CPU.

**Automático** hace una breve prueba de velocidad en esa página. Usa la GPU o la NPU solo si es al menos un 20 % más rápida que la CPU y responde bien.

Ejecuta **Comparar velocidad** antes de elegir. También muestra la respuesta del modelo: si no tiene sentido, quédate con la CPU. La GPU no siempre es más rápida. El primer inicio en la GPU tarda más porque se compilan sus programas. Los archivos `Q4_0` suelen ir mejor.

Si un modelo no se puede cargar, NOIR usa la CPU. Si el controlador cierra la aplicación, NOIR vuelve a la CPU en el siguiente inicio. La GPU y la NPU siempre usan una caché KV F16. La entrada de imágenes y los embeddings siguen en la CPU.

## Borrar { #delete }

Al eliminar un modelo local importado, se elimina el GGUF administrado de NOIR y el archivo de proyección asociado. No elimina un archivo de origen no relacionado fuera del almacenamiento administrado de NOIR.

Revise [Modelos](models.md), [Parámetros de generación](generation.md) y [Privacidad y seguridad](privacy.md). Solo la versión F-Droid incluye el Sandbox Alpine separado. No lo necesita para ejecutar modelos con llama.cpp.
