# YueShu Reader (Lector)

| Idioma | Doc |
| --- | --- |
| [简体中文](README.md) | Chino |
| [English](README_en.md) | Inglés |
| [Español](README_es.md) | Documento actual |
| [日本語](README_ja.md) | Japonés |
| [한국어](README_ko.md) | Coreano |
| [Français](README_fr.md) | Francés |

Un lector multipformato que prioriza el uso local, implementado de forma independiente en tres plataformas a partir de un diseño común:

| Plataforma | Stack | Directorio | Versión |
| --- | --- | --- | --- |
| Android | Kotlin + Jetpack Compose + Room | `android/` | v3.2.0 |
| Windows de escritorio (64 bits) | Electron + JS nativo | `desktop/` | v3.2.0 |
| Windows de escritorio (32 bits) | Igual, instalador aparte | `desktop/` | v3.2.0 (32 bits) |
| Web portátil | Igual, rama aparte | `web/` | v1.9.4 (ya no se desarrolla) |

Las dos versiones de escritorio comparten el mismo código y tienen las mismas funciones; solo difieren en la arquitectura de ejecución. Usan **AppIds y directorios de instalación independientes, así que pueden instalarse y actualizarse en paralelo**.

Compatible con EPUB (analizador propio), PDF, TXT, MD; estantería / listas de libros (un libro puede estar en varias, con portada / nota / orden manual) / marcadores / notas / índice, seis fondos de lectura, suscripciones RSS con colecciones multicategoría (portada / nota / orden; manual / abrir y actualizar / diario programado), traducción con IA, lectura en voz alta, recordatorios de estudio e insignias de lectura.

## Descarga

Los instaladores están en la página de [Releases](https://github.com/UbearILie/yueshu-reader/releases):

- `YueShuReader-Desktop-v3.2.0-Setup.exe`: instalador de Windows (64 bits, recomendado)
- `YueShuReader-Desktop-v3.2.0-Setup-x86.exe`: instalador de Windows (32 bits, para sistemas de 32 bits o equipos antiguos; convive con la versión de 64 bits)
- `YueShuReader-Android-v3.2.0.apk`: instalador de Android
- `YueShuReader-Web-v1.9.4-portable.zip`: versión web portátil (ya no se desarrolla), descomprime y abre con Chrome / Edge

> Las dos versiones de escritorio se instalan en directorios distintos («YueShu Reader» y «YueShu Reader 32位»), no se sobrescriben y mantienen datos separados. Si no sabes la arquitectura de tu sistema, instala la de 32 bits: también funciona en Windows de 64 bits.

## Estructura de directorios

```
android/   Proyecto Gradle (app/src contiene todo el código Kotlin y recursos)
desktop/   Proceso principal de Electron + capa de renderizado (src/ con index.html / js / res / vendor)
web/       Renderizado portátil y script de arranque, con su CSP y lógica de inyección propias
```

Las tres plataformas comparten el enfoque de análisis y se reconstruyen por plataforma. Android y escritorio usan el estilo Metro de Windows Phone 8/10: títulos Pivot grandes (Estantería / Suscripciones / Ajustes), mosaicos dinámicos con portada e imagen de titulares (Flip / Cycle, se puede activar o desactivar), esquinas rectas, sin sombras y un único color de acento de la paleta WP de 20 colores; el escritorio añade paleta de comandos y lectura enfocada.

## Compilación

**Android**: JDK 17, Android SDK (minSdk 26 / targetSdk 35), Gradle 8.9. Copia `android/local.properties.example` a `android/local.properties` y rellena `sdk.dir`, o usa la variable de entorno `ANDROID_HOME`, luego ejecuta `./gradlew assembleRelease`. El repositorio usa un espejo Maven de Tencent Cloud para acelerar las dependencias.

**Escritorio / Web**: Electron 33; ejecuta `npm install` en `desktop/`. El escritorio requiere Windows (bandeja, inicio automático, protocolo `app://local`).

## Firma y credenciales (importante)

La configuración de firma release está en `android/app/build.gradle.kts`. El keystore `android/keystore/reader.jks` **no está** en el repositorio y se mantiene localmente; la contraseña también se ha sacado del script y se lee de variables de entorno o `android/local.properties` (ver `android/local.properties.example`). Sin el keystore, la contraseña por sí sola no puede generar un APK que sobrescriba una instalación existente.

> Para compilar un release por tu cuenta, aporta tu propio keystore y configura las variables de entorno `READER_STORE_PASSWORD` / `READER_KEY_PASSWORD`, o escribe `reader.storePassword` / `reader.keyPassword` en `android/local.properties`. Los APK existentes están firmados con la misma clave; cambiarla impedirá a los usuarios actualizar sobre la instalación actual.

## Datos

Los datos del usuario (archivos de libros, portadas, `library.json`, marcadores, notas, artículos RSS, cachés de traducción y lectura) se guardan en el directorio de datos de cada plataforma y **nunca** entran en control de versiones. La estructura de nivel superior de `library.json` en escritorio se mantiene estable; las nuevas preferencias van a localStorage / almacenamiento ligero independiente.

## Otros

- Las fuentes preconfiguradas son solo un conjunto de URL RSS / Atom públicas, sin cuentas, claves ni datos de comportamiento del usuario.
- Los paquetes de distribución (APK / instaladores de Windows / zip web portátil) son archivos de Release o copias locales, no se escriben en el historial de Git.
- Este repositorio solo contiene código fuente y configuración de compilación, sin propuestas de diseño, registros de trabajo ni documentos internos.

## Licencia

MIT
