# ParlaLab

App Android para practicar listening, speaking y pronunciación en inglés. Es **gratis y funciona sin internet**: no usa cuentas, claves ni servicios de pago, y tus grabaciones no salen del teléfono.

- **Roleplay:** interpretas un personaje; los demás hablan, cada uno con su voz.
- **Question & Answer:** escuchas preguntas y respondes con tus palabras. Se compara el significado, no el texto.
- **Conversación con IA:** chateas en inglés, por voz o por texto, del tema que elijas y en uno de los 12 tiempos gramaticales. La IA corre en el teléfono.
- **Diálogo rápido con IA:** la IA escribe una oración con cada palabra de tu lista; la repites hablando o escribiendo y se califica como en Roleplay.

## Generar el APK con GitHub

1. Crea un repositorio y sube todo el contenido de esta carpeta, incluida la carpeta oculta `.github`.
2. Abre la pestaña **Actions**. La tarea **APK** empieza sola y ejecuta las pruebas antes de compilar.
3. Al terminar, descarga `ParlaLab.apk` desde **Releases**.
4. Ábrelo en el teléfono (Android 8 o superior) y permite la instalación.

En una computadora con Android Studio también basta con abrir la carpeta y elegir **Build > Build APK(s)**. La primera compilación descarga los modelos de voz (unos 300 MB).

## ParlaLab IA

El modo Conversación necesita un segundo APK que solo contiene datos: la IA, un traductor y un diccionario inglés-español. Se instala una vez, desde el enlace que muestra la app o desde **Releases > ParlaLab IA**. Va aparte para que actualizar ParlaLab no obligue a descargar más de un giga.

| Archivo | Modelo | Para |
|---|---|---|
| `ParlaLab-IA-completa-v2.apk` (1.3 GB) | Qwen3.5 2B | 6 GB de memoria o más. Conversa mejor |
| `ParlaLab-IA-ligera-v2.apk` (0.6 GB) | Qwen3.5 0.8B | 4 GB de memoria. Responde antes, con más errores |

Son apps distintas: puedes tener las dos y cambiar desde **Conversación con IA** o **Ajustes > Inteligencia artificial**. La que instalaste con una versión anterior sigue sirviendo, pero los archivos sin «v2» comparten identificador y se reemplazan entre sí. La app solo acepta datos firmados con su misma clave. La tarea **ParlaLab IA** de GitHub los genera cuando cambia la carpeta `ia`.

## Primer uso

La app usa las voces en inglés del teléfono. Si falta alguna, ofrece un botón para instalarla; esa descarga la hace Android una sola vez. La primera apertura prepara los modelos y tarda unos segundos.

## Qué hace cada motor

| Función | Motor libre | Dónde |
|---|---|---|
| Voces de los personajes | Voces instaladas en Android | `app/speech/DeviceTts.kt` |
| Reconocimiento de voz | Whisper Small (principal) o Vosk (rápido) | `app/src/main/cpp/whisper_engine.cpp`, `app/speech/WhisperRecognizer.kt`, `app/speech/VoskRecognizer.kt` |
| Evaluación fonética | PocketSphinx y comparación propia de sonidos | `app/src/main/cpp/phonetic.c`, `core/phonetics` |
| Significado de las respuestas | Reglas propias sobre WordNet | `core/semantic` |
| Conversación | Qwen3.5 con llama.cpp | `app/src/main/cpp/chat_engine.cpp`, `core/chat` |
| Significado de un texto seleccionado | Diccionario WikDict y traductor OPUS-MT con ONNX Runtime | `app/chat/LocalAi.kt`, `core/translate` |
| Tarjetas | Interfaz pública de AnkiDroid | `app/chat/AnkiDroid.kt` |
| Análisis de diálogos y preguntas | Analizador propio y revisión del usuario | `core/parser` |

### Whisper o Vosk

Se elige en **Ajustes > Reconocimiento de voz**. La app empieza con Whisper si el teléfono es de 64 bits y tiene 4 GB de memoria o más; si no, con Vosk. Si Whisper no se puede abrir, sigue con Vosk.

Whisper analiza normalmente ventanas de 30 segundos. Aquí la ventana se recorta a lo que dura la frase más 5 segundos, lo que reduce la espera unas 3 veces. Con menos margen, las frases cortas salían escritas varias veces; `tools/voz/medir.py` lo comprueba con voces reales. También se descarta el texto dudoso, porque con ruido o silencio Whisper tiende a inventar palabras.

Whisper corrige lo que oye: puede escribir *think* aunque se diga *sink*. Por eso la pronunciación la evalúa siempre un motor aparte.

### Evaluación fonética

La grabación se alinea con los sonidos esperados. En cada tramo se mide qué tan bien encaja el sonido correcto frente a todos los demás del inglés. Así se detectan sustituciones («θ sonó como s»), sonidos omitidos y palabras no dichas. Aparte se miden la fluidez, la sílaba acentuada y la variación del tono.

### Comparación de significados

Cada frase se reduce a sus datos: acciones, cosas, cantidades, horas, nombres y negación. Un dato distinto rechaza la respuesta aunque el resto coincida. Lo que ya decía la pregunta se puede omitir: a *What time do you wake up?* vale *At seven*.

Si una respuesta correcta no se reconoce, se puede agregar como válida desde el resultado y decirla de nuevo, o escribirla antes en la revisión (una por línea).

### Cuándo se acepta un intento

- **Roleplay:** coincidencia del texto de 80 o más y pronunciación de 70 o más.
- **Question & Answer:** ningún dato distinto, similitud de 75 o más y pronunciación de 70 o más.

Los mínimos se cambian en Ajustes. Solo se avanza desde `ACCEPT_OR_RETRY` con una evaluación aceptada; cualquier otro salto lanza una excepción.

### Resultado del intento

Al terminar de hablar aparece una hoja con lo que entendió la app y una nota general de 0 a 100. Al jalarla hacia arriba (o tocar «Ver detalles») muestra la comparación, el significado y la pronunciación palabra por palabra. Mientras está abierta, la práctica espera.

La nota general combina el contenido y la pronunciación; la más baja pesa el doble. Es solo informativa: para aceptar un intento cuentan los mínimos de arriba.

### Conversación con IA

- Cada respuesta, hablada o escrita, se revisa antes de enviarla. Si tiene errores gramaticales se muestran, con la corrección y el motivo, y se puede repetir o enviar igual. Si no tiene, se envía sola.
- Los errores no los busca la IA de conversación, sino un modelo pequeño que solo sabe corregir y va dentro de la app. En las 110 frases de `tools/gramatica/frases.tsv` detectó más errores que las dos IA. Las explicaciones salen de reglas: `core/grammar/GrammarNotes.kt`.
- Antes de empezar se elige: diálogo de la IA y del usuario (texto o audio), tema, tiempo gramatical, IA ligera o completa, acento y velocidad.
- Con «Ninguna», la conversación es libre, sin un tiempo fijo.
- Con «Todos», cada pregunta va en un tiempo distinto y salen los 12 antes de repetir alguno.
- La IA sola no respeta bien los tiempos: la app escribe el comienzo de cada pregunta («What had you already…») y la IA la termina. Está en `core/chat/Tense.kt` y `ChatWriter.kt`.
- Cada mensaje tiene un botón para traducirlo entero y otro para oírlo. Con la IA por audio, su texto queda oculto hasta tocar «Mostrar texto».
- Al mantener pulsada una palabra o seleccionar un texto aparecen tres opciones: **Reproducir**, **Significado** y **Anki**. La tarjeta se puede editar y se elige el mazo.
- El significado no lo da la IA, porque los modelos pequeños traducen mal: sale de un diccionario y de un traductor aparte.
- Las conversaciones se guardan en el teléfono y se pueden continuar.
- La IA se abre mientras eliges el tema, y por audio empieza a hablar en cuanto termina su primera oración.
- La velocidad de la última respuesta aparece bajo «Inteligencia artificial».

### Diálogo rápido con IA

- La lista se elige entre las que trae la app, las guardadas o una nueva, con una palabra o expresión por línea (hasta 40).
- La app comprueba que cada oración use la palabra, también conjugada o en plural, y si no, pide otra.
- Lo dicho se envía y se califica al terminar de hablar; lo escrito se confirma antes.
- La oración se puede traducir, reproducir y seleccionar, con las mismas opciones que en la conversación. Mientras se consulta un texto, la práctica espera.
- «Siguiente» se habilita con los mínimos de Roleplay; por escrito solo cuenta la coincidencia del texto.

## Estructura

```
core/    Kotlin puro: parsers, evaluación, máquinas de estados, estadísticas y sus pruebas
ia/      APK de datos con la IA, el traductor y el diccionario
app/     Android: Compose + MVVM, Room, micrófono, voces y código nativo
tools/   Script que genera los datos de idioma incluidos
```

## Límites conocidos

- El reconocimiento puede fallar con nombres propios y ruido, sobre todo con Vosk. Conviene hablar cerca del teléfono.
- Whisper usa unos 500 MB de memoria y tarda más en teléfonos sencillos.
- El modelo fonético se entrenó con inglés estadounidense. Con acento británico se admiten sus variantes más comunes.
- La comparación de significados cubre frases cotidianas. En textos muy técnicos o largos fallará más.
- En preguntas y respuestas, la corrección gramatical cubre unos 30 errores frecuentes.
- En la conversación, el corrector se salta algunos errores y a veces marca algo que estaba bien. Whisper también corrige solo algunos fallos al escribir lo que oye: esos no se ven.
- No se importan PDF.
- La IA es pequeña: conversa con soltura, pero puede inventar datos. No sirve como fuente de información.

## Prueba en el teléfono

- [ ] Roleplay con el ejemplo: elegir Customer y completar el diálogo. Cada personaje suena distinto.
- [ ] Decir otra frase: no avanza y marca las diferencias.
- [ ] Preguntas: «I get up at 7 AM» se acepta y «I go to work by car» se rechaza.
- [ ] Decir *think* como *sink*: el resultado señala el sonido.
- [ ] Negar el micrófono, quedarse en silencio y recibir una llamada: la app lo explica y retoma el mismo turno.
- [ ] Conversación: decir una frase con un error, repetirla, enviarla, seleccionar una palabra y guardarla en AnkiDroid.
- [ ] Modo avión: todo sigue funcionando.
- [ ] Progreso: aparecen la sesión, las palabras difíciles y el tiempo.

Las licencias del software incluido están en Ajustes > Ver licencias.
