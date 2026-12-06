# Atomic

App Android nativa (Kotlin + Jetpack Compose, estilo iOS) para leer manga, manhwa, novelas y libros, y ver anime y películas, con un **transformador** que convierte sitios web en plugins auto-instalables.

## Estado
Fase 1/3 en marcha: estructura base + capturador de red del transformador.

- `transformer/NetworkSniffer.kt`: captura en 3 capas (intercepción del WebView, script en todos los frames que espía fetch/XHR/DOM, clasificador).
- `transformer/SiteAnalyzer.kt`: clasifica el sitio (anime, película, manga, manhwa, novela) y da viabilidad y faltas.
- `plugin/PluginManifest.kt`: formato de plugin declarativo.

## Fases
1. Núcleo: formato de plugin, cargador, biblioteca y lector de manga.
2. Lectores y reproductor (manhwa vertical, novela, Media3/ExoPlayer con HLS).
3. Transformador v1: WebView de captura y mapeo asistido.
4. Transformador v2: detección automática de acciones y reporte de viabilidad.
5. Video avanzado: extractores de iframes y servidores.
6. Cuentas: login, sesión cifrada (Keystore), sincronización de progreso.

## Compilar
GitHub Actions compila el APK en cada push a `main`: pestaña **Actions → Build APK → Artifacts → atomic-debug-apk**.

## Nota legal
Atomic es una herramienta. No incluye fuentes ni contenido; cada usuario es responsable de los sitios que agrega.
