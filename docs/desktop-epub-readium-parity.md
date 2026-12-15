# Paridad ReadiumCSS para el Visor EPUB Nativo de Desktop

> **Documento vivo de investigación, diseño y seguimiento.**  
> Última actualización: 2026-12-15  
> Estado global: **Completado — Fases 1–3 implementadas**

---

## 1. Contexto y objetivo

En Android, NEXO utiliza Readium Mobile (`EpubNavigatorFragment` + ReadiumCSS) a través de `ReadiumPreferencesMapper.kt`. En Desktop, en cambio, contamos con un visor EPUB nativo propio (`EpubNativeViewer.svelte` + `useEpubRender.svelte.ts` + `readerCssBuilder.ts`) que renderiza cada capítulo dentro de un `iframe` `about:srcdoc`.

**Objetivo:** acercar la calidad tipográfica, semántica y de navegación del visor nativo de Desktop al comportamiento de ReadiumCSS y a la paridad funcional con Android, **sin abandonar nuestro motor propio**.

### Por qué mantenemos el motor propio en Desktop
- **Estabilidad de CFI y resaltados:** los rangos CFI y la CSS Custom Highlight API dependen de que el DOM del capítulo no sea reescrito de forma destructiva.
- **Diccionario inline y búsqueda full-text:** integrados directamente con el árbol DOM del `iframe` (`__cfiBridge`, `useEpubDictionaryMarks`, `epubSearchSource`).
- **CSP limpio y carga local instantánea:** el `srcdoc` con recursos locales (`asset://`) evita servidores HTTP internos o dependencias pesadas de runtime.
- **Control fino de paginación y láminas:** ya contamos con detección de capítulos de solo imágenes (`epubImageFit.ts`), emparejamiento de mapas a doble lámina (`IMAGE_PAIR_ATTR`), zoom por píxeles naturales y fallback de scroll interno para tablas altas.

### Base ReadiumCSS ya adoptada en `readerCssBuilder.ts`
Desktop ya incorpora varias reglas estructurales portadas de `ReadiumCSS-base` y `ReadiumCSS-html5patch`:
- **S1 / R1a (Fragmentación):** `break-inside: avoid` en `h1..h6`, `blockquote`, `figure`, `figcaption`, `table`, `pre`, `img`, `svg`, `tr`, `dt`; `break-after: avoid` en `h1..h6`, `dt`, `hr`, `caption`.
- **S2 / R1b (Límites de partición silábica):** `hyphenate-limit-chars: 6 3 3`, `hyphenate-limit-lines: 3`, y exclusión de guionado en `h1..h6`, `code`, `pre`, `figcaption`, `caption`, `var`, `dt`, `address`, `center`.
- **S3 (Baseline i18n / CJK / MathML):** `ruby-position: over`, `line-break: strict` en `:lang(ja|zh|ko)`, pilas de fuentes CJK sin `!important` y pila matemática para `<math>`.
- **R2 (Variantes OpenType):** `oldstyle-nums proportional-nums` en `body`, `lining-nums tabular-nums` en `table`, `lining-nums proportional-nums` en `h1..h6` y `dt`.
- **R3 (Cursivas CJK):** `font-style: normal` en `em`, `i`, `cite`, `dfn` dentro de `:lang(ja|zh|ko)`.

---

## 2. Investigación de ReadiumCSS: qué hace exactamente vs qué tenemos en Desktop

### 2.1 Tabla comparativa

| Capacidad | ReadiumCSS / Android (`ReadiumPreferencesMapper.kt`) | Estado actual en Desktop (`readerCssBuilder.ts` / `EpubNativeViewer.svelte`) | Brecha |
| :--- | :--- | :--- | :--- |
| **Estilos del libro (`publisherStyles` / `editorValues`)** | Switch `editorValues` (default `true`). Cuando está **ON**, respeta el CSS del editor para interlineado y alineación; solo aplica tema, tamaño de fuente, márgenes, columnas y paginación. Tocar interlineado o alineación apaga automáticamente `editorValues` (`AppearanceSections.kt`). | No existe el concepto ni el switch. `readerCssBuilder.ts` inyecta siempre `line-height`, `text-align`, `paragraphSpacing` (`margin-bottom` + `text-indent: 0`) y `letter-spacing` con `!important` sobre todos los elementos. | **Alta.** Libros con maquetación cuidada (epígrafes, poemas, sangrías editoriales, interlineado propio) son aplastados incondicionalmente. |
| **Protección de alineación en títulos y bloques especiales** | `--USER__textAlign` apunta a cuerpo de texto (`p`, `li`, `div` genéricos) evitando destruir encabezados (`h1..h6`), `figcaption`, epígrafes o bloques con alineación explícita del autor. | `body p, body div, body li, body dd, body dt, body blockquote, body h1..h6 { text-align: ... !important; }` fuerza la misma alineación en **todo**, rompiendo títulos centrados, epígrafes a la derecha y dedicatorias. | **Alta.** Incluso con estilos personalizados activos, `h1..h6` y bloques centrados/epígrafes pierden su jerarquía visual. |
| **Notas al pie EPUB 3 (`aside[epub:type="footnote"]` y `noteref`)** | Oculta `<aside epub:type="footnote">` / `<aside role="doc-footnote">` del flujo principal cuando hay popover de notas; reconoce `a[epub:type~="noteref"]` / `a[role~="doc-noteref"]` como disparadores de nota. | `resolveFootnoteNote` ya extrae texto de `#fragment` (incluyendo `aside`) y `EpubNativeViewer` muestra popover intra-capítulo y cross-chapter. Pero los `<aside epub:type="footnote">` **quedan visibles inline** duplicando texto y `epubLinkResolver.ts` no inspecciona `epub:type` ni `role`. | **Media.** Duplicación visual de notas EPUB 3 en el flujo y falta de clasificación semántica de `noteref`. |
| **Figuras, imágenes, tablas, código, listas y `<hr>`** | Mantiene `figure` + `figcaption` juntos, distingue imágenes inline pequeñas de bloques, hace wrap seguro en `pre`/`code` sin cortar columnas, preserva sangrías de `ul`/`ol` y normaliza `<hr>`. | Ya tiene `break-inside: avoid` (S1), techo de altura en paginado (`buildPaginatedMediaCeiling`), fallback scroll en tablas (`buildPaginatedTableFallback`) y `pre { white-space: pre-wrap }`. Faltan: `figcaption { break-before: avoid }`, resguardo para `<pre>` altos en paginado, cuidado de imágenes inline pequeñas, protección de listas anidadas frente a `margin-bottom`/`text-indent: 0`, y normalización limpia de `<hr>`. | **Media.** Casos borde en libros técnicos, ensayos con listas/código y ediciones con ornamentos inline. |
| **Historial de saltos ("Volver adonde estaba")** | Pila de navegación para volver con un toque tras saltar por nota al pie, enlace interno, TOC o búsqueda. | `closeLinkPopover` restaura `returnScroll` solo si se cierra el popover sin navegar. Tras pulsar "Ir a la nota", "Ir a la sección", elegir en el TOC o abrir un resultado de búsqueda, no hay forma rápida de regresar al punto anterior. | **Alta (UX).** El lector pierde su posición al explorar notas, referencias cruzadas o resultados de búsqueda. |

---

### 2.2 Detalle técnico de los mecanismos de ReadiumCSS

#### a) `publisherStyles` (`editorValues`) ON vs OFF y protección de alineaciones

- **En ReadiumCSS:**
  - Históricamente (v1), `ReadiumCSS-after.css` condicionaba las sobreescrituras tipográficas agresivas (`line-height`, `text-align`, `paragraphSpacing`, `letter-spacing`, `word-spacing`, `hyphens`) a la bandera `--USER__advancedSettings: readium-advanced-on`. En v2 el mecanismo se simplificó a variables `--USER__*` directas, pero las apps Readium (incluido Readium Mobile en Android) exponen el toggle **`publisherStyles`** para decidir si se inyectan o no esas sobreescrituras.
  - En nuestro Android (`ReaderSettings.kt:151-163` y `ReadiumPreferencesMapper.kt:88-136`):
    - `editorValues: Boolean = true` mapea 1:1 a `EpubPreferences(publisherStyles = editorValues)`.
    - **Siempre activos (ON u OFF):** tema (`theme`, `backgroundColor`, `textColor`), tamaño de fuente (`fontSize`), márgenes (`pageMargins`), modo scroll vs paginado (`scroll`), columnas (`columnCount`), dirección de lectura y fuente si el usuario eligió una distinta a `Original`.
    - **Solo activos cuando `publisherStyles` está OFF:** `lineHeight`, `textAlign` (y en Desktop además `paragraphSpacing` y `letterSpacing`, que alteran directamente el ritmo y la sangría diseñada por el editor).
    - **Patrón UX clave en Android (`AppearanceSections.kt:469-550`, `TextLayoutGroup`):** cuando `editorValues` está ON, los controles de interlineado y alineación se atenúan visualmente (`alpha = 0.55f`) pero **siguen siendo clicables**; tocar cualquiera de ellos desactiva automáticamente `editorValues = false` y aplica el cambio. Ningún control queda "muerto".
- **Protección de alineaciones (`text-align`):**
  - ReadiumCSS evita aplicar `text-align: var(--USER__textAlign) !important` sobre `h1..h6`, `figcaption`, `figure`, `center` y bloques cuya intención editorial es explícitamente centrada o alineada a la derecha (títulos de capítulo, epígrafes, dedicatorias, atribuciones, versos).
  - En Desktop, cuando `publisherStyles === false`, la regla de `text-align` debe enfocarse en bloques de prosa (`body p, body li, body dd, body dt`) y **excluir** encabezados (`h1..h6`), `figcaption`, `figure`, `center`, bloques con atributo `align` o `style*="text-align"`, y contenedores semánticos de epígrafe/cita (`[epub\:type~="epigraph"]`, `[role~="doc-epigraph"]`, `.epigraph`, `.dedication`, `.poetry`, `.verse`).

#### b) Notas al pie EPUB 3 (`epub:type="footnote"` / `role="doc-footnote"` / `noteref`)

- **Marcado estándar EPUB 3 + DPUB-ARIA:**
  ```html
  <p>
    Texto principal con cita
    <a href="#fn1" epub:type="noteref" role="doc-noteref" id="ref1">1</a>.
  </p>
  <aside epub:type="footnote" role="doc-footnote" id="fn1">
    <p>1. Contenido de la nota al pie.</p>
  </aside>
  ```
- **Comportamiento en Readium / Thorium:**
  - Al disponer de un visor emergente (popover) de notas, el sistema oculta del flujo principal los `<aside>` marcados como `footnote` / `doc-footnote` usando `display: none !important;` para que no aparezcan incrustados en medio del capítulo.
  - **Importante:** no ocultar `<section epub:type="endnotes">` ni `<ol>` de capítulos dedicados exclusivamente a notas finales, porque el lector puede navegar al capítulo de notas y esperaría leerlas ahí. El ocultamiento automático se limita a `<aside epub:type~="footnote">` y `<aside role~="doc-footnote">`.
  - **Invariante CFI en NEXO:** ocultar exclusivamente mediante CSS (`display: none !important;`), **jamás eliminar nodos del DOM** en `sanitizeEpubHtml` ni en `buildChapterSrcdoc`. Así los índices de hijos de CFI permanecen idénticos y `resolveFootnoteNote` sigue leyendo `target.textContent` sin cambios (en el DOM, `textContent` lee elementos con `display: none` sin problema).
  - En `epubLinkResolver.ts` / `EpubNativeViewer.svelte`: detectar explícitamente `a[epub\:type~="noteref"]` y `a[role~="doc-noteref"]` (revisando `anchor.getAttribute('epub:type')` y `anchor.getAttribute('role')`) para clasificar el clic como nota al pie con prioridad y estilizar el superíndice si el editor no lo hizo.

#### c) Figuras, imágenes, tablas, código, listas y `<hr>` en modo paginado

- **`figure` + `figcaption`:**
  - `figure` ya tiene `break-inside: avoid !important;`. Añadir `figcaption { break-before: avoid !important; page-break-before: avoid !important; }` garantiza que una leyenda nunca quede huérfana en la columna siguiente.
  - Ajustar márgenes de `figure` en paginado (`margin: 1em auto` en lugar de `2em auto` excesivo cuando compite con la altura de columna) y permitir que su `text-align: center` no sea pisado por la alineación de cuerpo.
- **Imágenes inline pequeñas vs ilustraciones:**
  - Las ilustraciones de bloque (`[data-nexo-solo]`, `[data-nexo-stacked]` o dentro de `figure`) deben centrarse y escalarse hasta el techo de columna (`paginatedContentCeiling`).
  - Las imágenes inline dentro de texto (`p img`, `li img`, `span img` que no tengan `SOLO_IMAGE_ATTR` ni `STACKED_IMAGE_ATTR`) deben conservar `display: inline; vertical-align: middle;` para no partir líneas en fórmulas, íconos o capitulares gráficos.
- **`pre` / `code`:**
  - Ya tenemos `white-space: pre-wrap !important; overflow-x: auto !important; overflow-wrap: break-word !important;`.
  - Añadir `tab-size: 4;` y en modo paginado aplicar un fallback análogo al de `buildPaginatedTableFallback` (`max-height: ${ceiling} !important; overflow: auto !important;`) para que un bloque `<pre>` más alto que la página no quede recortado por `html { overflow-y: hidden }` debido a `break-inside: avoid`.
- **`ul` / `ol`:**
  - Proteger la sangría de listas (`padding-inline-start`) y evitar que la regla `body p, body div { text-indent: 0 }` o márgenes de párrafo colapsen o inflen listas anidadas (`li > p:last-child { margin-bottom: 0 }` cuando aplica espaciado personalizado).
- **`<hr>`:**
  - Normalizar separadores temáticos con estilo limpio y discreto (`border: 0; border-top: 1px solid ...; margin: 1.5em auto; width: 40%;` sin `!important` donde el editor provea su propio ornamento, manteniendo el color temático de `getThemeStyles`).

#### d) Historial de saltos ("Volver adonde estaba")

- Cada salto **no lineal** (es decir, cualquier navegación que no sea pasar página adyacente ni hacer scroll manual) guarda un snapshot de la posición de origen antes de moverse:
  - Origen: `{ chapterIndex, spineIndex, cfi, page, scrollTop, label }`.
  - Disparadores de push:
    1. Enlace interno aceptado desde el popover: **"Ir a la nota"** / **"Ir a la sección"** (`navigateToLinkTarget` en `EpubNativeViewer.svelte`).
    2. Selección de capítulo en el **Índice (TOC)** (`handleTocNavigate` en `ReaderWorkspace.svelte` / `useReaderNavigation.svelte.ts`).
    3. Salto a un **resultado de búsqueda** (`onSearchJump` / `handleSearchTargetLocator`).
- Al existir al menos una entrada en la pila, se muestra una píldora flotante discreta (ej. `← Volver a Prólogo` + botón `×`).
- Al hacer clic o pulsar **`Alt+Left`**, se hace `pop` de la pila, se restaura la ubicación exacta (`chapterIndex` + `cfi` / `page` / `scrollTop`) sin empujar un nuevo salto al historial, y la píldora se actualiza a la entrada anterior o se oculta si la pila queda vacía.

---

## 3. Plan de implementación en 3 fases (Checklist vivo)

### Fase 1 — Estilos del libro (`publisherStyles`) y protección de alineación

**Decisión de diseño sobre el valor por defecto (`default`):**
- En Android (`ReaderSettings.kt:163`), `editorValues` es **`true`** por defecto para que todo libro recién abierto respete su maquetación editorial.
- **Trade-off en Desktop:** usuarios existentes de Desktop ya pueden tener guardados valores personalizados de `lineHeight`, `textAlign`, `paragraphSpacing` o `letterSpacing`. Si ponemos `publisherStyles = true` a ciegas sin migración, esos usuarios verán cambiar su lectura al actualizar.
- **Estrategia recomendada:**
  - Default para instalaciones nuevas y `resetToDefaults()`: **`publisherStyles: true`** (paridad con Android).
  - En lectura de preferencias (`tauriClient.ts`): si la clave `reader.publisherStyles` **no existe aún** en SQLite, inferir `false` **solo si** el usuario ya persistió algún valor distinto de los defaults históricos (`lineHeight !== 1.8`, `textAlign !== 'left'`, `paragraphSpacing !== 0.5`, `letterSpacing !== 0`); en caso contrario, `true`. Así no rompemos a usuarios actuales y los nuevos obtienen paridad con Android.

**Checklist de Fase 1:**
- [x] **Modelo y persistencia:** añadir `READER_PUBLISHER_STYLES_SETTING_KEY = 'reader.publisherStyles'` y `publisherStyles: boolean` en `desktop/src/lib/shared/types/settings.ts`.
- [x] **Persistencia / migración segura:** leer, sanitizar y guardar `reader.publisherStyles` en `desktop/src/lib/shared/api/tauriClient.ts` (con detección de overrides previos cuando la clave no existe) y actualizar `resetToDefaults()` en `desktop/src/lib/features/reader/chrome/useReaderTextSettings.svelte.ts`.
- [x] **UI en panel de texto (paridad Android):** añadir el switch **"Estilos del libro"** con subtítulo dinámico (ON/OFF) en `desktop/src/lib/features/reader/chrome/ReaderTextSettings.svelte` y claves i18n en `messages.es.ts` / `messages.en.ts`.
- [x] **Auto-desactivación sin controles muertos:** al modificar `lineHeight`, `textAlign`, `paragraphSpacing` o `letterSpacing` (tanto desde `ReaderTextSettings.svelte` como desde `useReaderTextSettings.svelte.ts`), establecer `publisherStyles: false` automáticamente; atenuar visualmente esos controles cuando `publisherStyles === true` sin deshabilitarlos.
- [x] **Motor CSS (`readerCssBuilder.ts` + `useEpubRender.svelte.ts`):**
  - Añadir `publisherStyles?: boolean` a `ReaderCssOptions` y cablearlo desde `EpubNativeViewer.svelte` → `useEpubRender.svelte.ts`.
  - Cuando `publisherStyles === true`: omitir los overrides forzados de `line-height`, `text-align`, `paragraphSpacing` (`margin-top`/`margin-bottom`/`text-indent: 0`) y `letter-spacing`; mantener tema, `fontSize`, `margins`, `direction`, paginación, columnas, limpieza de fondos duros y salvaguardas (`S1..S3`, `R1..R3`).
  - Cuando `publisherStyles === false`: aplicar los overrides del usuario, pero **proteger `h1..h6`, `figcaption`, `figure`, `center`, `[align]`, `[style*="text-align"]` y epígrafes** en la regla de `text-align`.
- [x] **Fixture y tests:** actualizar `desktop/scripts/u1-css-fixture.json` (`scripts/u1-capture-css-fixture.mts`), añadir tests unitarios en `readerCssBuilder.test.ts`, `ReaderTextSettings.test.ts`, `useReaderTextSettings.test.ts` y `tauriClient.test.ts`.
- [ ] **Verificación visual / CDP:** comprobar en *El gen* (títulos centrados, epígrafes, párrafos con sangría) alternando `publisherStyles` ON/OFF y tocando interlineado/alineación.

---

### Fase 2 — Píldora "← Volver adonde estaba" (historial de saltos)

**Diseño del stack (`jumpHistory`):**
- Tipo `ReaderJumpLocation`: `{ chapterIndex: number; spineIndex: number; cfi: string | null; page: number; scrollTop: number; label: string }`.
- Módulo puro/reactivo dedicado: `desktop/src/lib/features/reader/viewer-epub/useEpubJumpHistory.svelte.ts` (o en `chrome/useReaderJumpHistory.svelte.ts` si se desea extensible), con tope de 20 entradas, deduplicación si el destino coincide con el origen, y `reset()` al cambiar de libro.
- Etiqueta (`label`): título del capítulo origen resuelto desde el TOC (ej. `"Prólogo"`, `"Capítulo 3"`), o fallback localizado (`"posición anterior"`).

**Checklist de Fase 2:**
- [x] **Estado del historial:** crear `useEpubJumpHistory.svelte.ts` con `push`, `pop`, `clear`, `current`, `hasHistory`, deduplicación consecutiva y límite de pila (10 por defecto, configurable).
- [x] **Captura en enlaces internos y notas:** en `EpubNativeViewer.svelte` (`navigateToLinkTarget`), capturar la ubicación actual (`chapterIndex`, último CFI / CFI visible, página actual en paginado, `scrollTop`, título del capítulo actual) y hacer `push` antes de navegar.
- [x] **Captura en TOC y búsqueda:** en `useEpubBridge.svelte.ts` (`onBeforeJump` en `externalTocNavigate` y `searchTargetLocator`) y `EpubNativeViewer.svelte`, registrar la ubicación de origen antes de ejecutar el salto (sin disparar en `ContinueReading` ni en pasos secuenciales).
- [x] **Restauración exacta:** implementar `jumpBack()` en `EpubNativeViewer.svelte` para restaurar capítulo + posición exacta (CFI alineado al tope / página en modo paginado, `scrollTop` / CFI en modo scroll) sin generar un nuevo `push`, y limpiar el historial al cambiar de libro.
- [x] **UI flotante discreta:** crear componente `ReaderJumpBackPill.svelte` montado en `EpubNativeViewer.svelte` (respetando modo fullscreen/`chromeVisible` de `ReaderWorkspace.svelte`), mostrando `← Volver a {label}` + botón `×` de descarte, respetando los 4 temas de lectura y `prefers-reduced-motion`, y añadiendo claves i18n en `messages.es.ts` / `messages.en.ts`.
- [x] **Atajo de teclado:** conectar `Alt+Left` al `jumpBack()` (tanto en ventana padre desde `ReaderJumpBackPill.svelte` como reenviado desde el `iframe` en `epubChapterRuntime.ts`) sin interferir con inputs enfocados ni modales abiertos.
- [x] **Tests unitarios:** tests del stack (`useEpubJumpHistory.test.ts`, 8 tests) y del componente/atajo de la píldora (`ReaderJumpBackPill.test.ts`, 7 tests); pendiente verificación visual CDP opcional.

---

### Fase 3 — Notas EPUB 3 (`aside[epub:type="footnote"]`) + reglas ReadiumCSS de tablas, figuras y listas

**Checklist de Fase 3:**
- [x] **Ocultamiento seguro de notas EPUB 3 (CFI-safe):** añadir en `readerCssBuilder.ts` regla CSS para ocultar `aside[epub\:type~="footnote"], aside[epub\:type~="rearnote"], aside[role~="doc-footnote"], aside[role~="doc-rearnote"] { display: none !important; }` sin remover los nodos del DOM, manteniendo visibles las secciones/capítulos de notas finales (`section[epub\:type~="endnotes"]`).
- [x] **Estilizado de referencias `noteref`:** añadir regla discreta (sin `!important` agresivo donde el editor ya estilice) para `a[epub\:type~="noteref"], a[role~="doc-noteref"]` asegurando legibilidad como superíndice (`vertical-align: super; font-size: 0.78em; line-height: normal;`).
- [x] **Detección semántica de `noteref`:** añadir helper `isFootnoteReference(anchor: Element)` en `desktop/src/lib/features/reader/viewer-epub/epubLinkResolver.ts` comprobando `epub:type` (`noteref`) y `role` (`doc-noteref`), y usarlo en `EpubNativeViewer.svelte` (`handleIframeLinkClick`) para garantizar que el popover lo trate como nota al pie incluso si el destino es cross-chapter o tiene marcado atípico.
- [x] **Verificar `resolveFootnoteNote` con `<aside>` oculto:** añadir casos de test en `desktop/src/test/unit/epub/epubFootnote.test.ts` verificando que `resolveFootnoteNote` extrae correctamente el texto de `<aside epub:type="footnote" role="doc-footnote" style="display:none">` y `<aside epub:type="rearnote">`.
- [x] **Reglas ReadiumCSS de figuras e imágenes:**
  - Añadir `body figcaption { break-before: avoid !important; page-break-before: avoid !important; opacity: 0.85; }` y asegurar que `figure` mantenga `text-align: center` y márgenes comedidos (`1em auto`) en paginado.
  - Diferenciar imágenes inline pequeñas dentro de párrafos/listas (`body :is(p, li, span, a) img:not([data-nexo-image-solo]):not([data-nexo-image-stack]) { display: inline; vertical-align: middle; }`) frente a láminas `SOLO_IMAGE_ATTR` / `STACKED_IMAGE_ATTR`.
- [x] **Reglas ReadiumCSS de `pre` / `code`:** añadir `tab-size: 4 !important` y fallback de altura acotada con scroll interno en modo paginado (`buildPaginatedCodeFallback`) para que bloques `<pre>` largos no se recorten verticalmente.
- [x] **Reglas ReadiumCSS de `ul` / `ol` y `<hr>`:**
  - Proteger listas (`ul`, `ol`, `li > p`) para que mantengan su sangría editorial (`padding-inline-start: 1.5em`) y no sufran doble sangría o doble espaciado en listas anidadas.
  - Normalizar `<hr>` limpio (`border: none; border-top: 1px solid color-mix(in srgb, currentColor 18%, transparent); margin: 1.5em auto; width: 35%;`) y coherente con los 4 temas (`paper`, `sepia`, `night`, `oled`).
- [x] **Fixture y tests:** regenerar y verificar `desktop/scripts/u1-css-fixture.json` (`scripts/u1-capture-css-fixture.mts verify`), y ampliar tests en `readerCssBuilder.test.ts`, `epubLinkResolver.test.ts` y `epubFootnote.test.ts`.

---

## 4. Registro de progreso / Bitácora

| Fase | Descripción | Estado | Fecha | Commit | Notas de verificación |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Fase 0** | Investigación ReadiumCSS + especificación y plan | **Hecho** | 2026-12-15 | — | Documento creado en `docs/desktop-epub-readium-parity.md` |
| **Fase 1** | Estilos del libro (`publisherStyles`) y protección de alineación | **Hecho** | 2026-12-15 | `2287f947` | `check:lockstep`, `check`, `lint`, `format:check`, `build`, `test` y fixture U1 (101 casos) en verde; pendiente verificación visual CDP opcional |
| **Fase 2** | Píldora "← Volver adonde estaba" (historial de saltos) | **Hecho** | 2026-12-15 | `85ac7836` | `check:lockstep`, `check`, `lint`, `format:check`, `build` y `test` (421 archivos, 4673 tests) en verde; pendiente verificación visual CDP opcional |
| **Fase 3** | Notas EPUB 3 (`aside[epub:type="footnote"]`) + figuras, tablas, código y listas | **Hecho** | 2026-12-15 | — | `u1 verify` (101 casos), `check:lockstep`, `check`, `lint`, `format:check`, `build` y `test` (421 archivos, 4684 tests) en verde |
