# Recorridos guiados (Android + escritorio)

Fuente única para ambas apps. Mismos ids, pasos, textos y métricas en las dos; solo cambia
la palabra del gesto. Backend: `supabase/migrations/20261208000001_user_preferences_completed_tours.sql`.

## Principios

- Cortos (1–4 pasos), contextuales: cada recorrido aparece la primera vez que el usuario llega
  a ese lugar, nunca todos al arrancar.
- Siempre saltables: botón «Saltar», Escape (escritorio) o Atrás (Android). Saltar cuenta como
  completado: no vuelve a salir.
- Solo después del splash de lanzamiento y del onboarding existente (meta diaria y
  notificaciones: `OnboardingGate` en Android, pantallas `onboarding_goal_*` en escritorio).
- Nunca empieza con un diálogo, hoja inferior, menú o panel abierto. Si se abre uno durante un
  paso, el recorrido se pausa y se reanuda en ese paso al cerrarse (salvo el paso 3 de `reader_v1`,
  que vive dentro del menú de selección).
- Un solo recorrido a la vez. Si dos coinciden, gana el del orden: `library_v1`, `reader_v1`,
  `tip_first_highlight_v1`.
- Repetibles desde Ajustes ▸ «Ver recorridos de nuevo».

## Recorridos

`{gesture}` = verbo de toque al inicio de frase. `{select_gesture}` = gesto de selección.

| Placeholder | Android es | Android en | Escritorio es | Escritorio en |
|---|---|---|---|---|
| `{gesture}` | Toca | Tap | Haz clic en | Click |
| `{select_gesture}` | Mantén pulsada | Long-press | Haz doble clic en | Double-click |

Botones comunes: «Siguiente» / "Next", «Saltar» / "Skip", «Listo» / "Done" (último paso),
«Entendido» / "Got it" (tips de un paso). Indicador «1 de 4» / "1 of 4".

### `library_v1` — Biblioteca (2 pasos)

Disparo: primera vez que la biblioteca es visible tras el onboarding.

| # | Ancla | es | en |
|---|---|---|---|
| 1 | Botón «Importar libro» | **Empieza tu biblioteca** — {gesture} «Importar libro» para añadir tus EPUB o PDF, o prueba con un libro gratis. | **Start your library** — {gesture} "Import book" to add your EPUB or PDF files, or try a free book. |
| 2 | Entrada de búsqueda / Descubrir | **Encuentra libros gratis** — Busca entre miles de clásicos de dominio público y añádelos a tu biblioteca. | **Find free books** — Search thousands of public-domain classics and add them to your library. |

El paso 1 lleva un segundo botón: «Probar con un libro gratis» / "Try a free book" (ver
Libro de muestra). Pulsarlo completa `library_v1` (`tour_completed`) y abre el libro al terminar
la descarga; ahí arranca `reader_v1`.

### `reader_v1` — Lector (4 pasos)

Disparo: primera apertura de cualquier libro (muestra o propio) con la primera página pintada.

| # | Ancla | es | en |
|---|---|---|---|
| 1 | Centro de la página | **Controles a mano** — {gesture} el centro de la página para mostrar u ocultar los controles. | **Controls on demand** — {gesture} the center of the page to show or hide the controls. |
| 2 | Una palabra de la página | **Selecciona esta palabra** — {select_gesture} la palabra marcada. Seguimos en cuanto la selecciones. | **Select this word** — {select_gesture} the marked word. We'll continue as soon as it's selected. |
| 3 | Menú de selección | **Subraya y consulta** — Elige un color para subrayar, o abre el diccionario y la definición. | **Highlight and look up** — Pick a color to highlight, or open the dictionary and definition. |
| 4 | Botón Aa | **Lee a tu manera** — En Aa cambias la fuente, el tamaño del texto y el tema. | **Read your way** — Use Aa to change the font, text size and theme. |

- Paso 2 es interactivo: sin «Siguiente», solo «Saltar». Avanza cuando hay una selección
  real (no hace falta que sea exactamente la palabra marcada). Palabra marcada: la primera de
  5+ letras visible en la página actual.
- Si no hay palabra anclable (PDF sin capa de texto, página en blanco), se omiten los pasos 2
  y 3 sin contarlo como salto; el recorrido sigue en el paso 4.
- Al terminar o saltar, se limpia la selección si el usuario no subrayó nada.

### `tip_first_highlight_v1` — Tip de un paso

Disparo: justo después de crear el primer subrayado de la cuenta. Si ocurre durante `reader_v1`,
se muestra al terminar ese recorrido.

| Ancla | es | en |
|---|---|---|
| Entrada a la lista de notas y subrayados del lector | **Tus subrayados, guardados** — Encuéntralos aquí cuando quieras, junto a las notas de este libro. | **Your highlights, saved** — Find them here anytime, along with your notes for this book. |

Límites de texto: título ≤ 5 palabras, cuerpo ≤ 18 palabras. Las claves i18n siguen el
patrón `tour_<id>_<n>_title` / `tour_<id>_<n>_body`.

## Libro de muestra

| Idioma app | Libro | Gutenberg | EPUB |
|---|---|---|---|
| es (y cualquier idioma ≠ en) | Gustavo Adolfo Bécquer, *Obras escogidas* (abre con las Leyendas: «Maese Pérez el organista», «Los ojos verdes»…) | #53552 | `https://www.gutenberg.org/ebooks/53552.epub3.images` |
| en | Lewis Carroll, *Alice's Adventures in Wonderland* | #11 | `https://www.gutenberg.org/ebooks/11.epub3.images` |

Ambos dominio público (`copyright: false`), verificados con descarga real (HTTP 200,
`application/epub+zip`, 1,2 MB y 189 KB). Se descarta #10814 (Bécquer anotado en inglés).

Reglas:

- Reutilizar el camino de descarga del catálogo, sin código de red nuevo:
  - Android: `DownloadAndImportBookUseCase(userId, book)` con un `CatalogBook` constante
    (título, autor, `downloadUrl` de arriba). Ya evita duplicados: si el libro existe, se abre.
  - Escritorio: `DiscoverDomainState.startDownloadUrl(book, url)` con el mismo `CatalogBook`.
- Necesita red. Sin conexión o si falla: mensaje corto «Necesitas conexión para descargar el
  libro de muestra.» / "You need a connection to download the sample book." y el botón
  «Importar libro» sigue disponible. El recorrido no se reabre.
- El libro importado es un libro normal (se puede borrar, se sincroniza como cualquier otro).

## Estado «ya visto»

- Fuente de verdad por cuenta: `user_preferences.completed_tours text[]`.
- Escritura: SOLO por RPC. Nunca escribir `completed_tours` con upsert a la tabla (el guard LWW
  de la fila descartaría o pisaría cambios de otro dispositivo).
  - `mark_tour_completed(p_tour_id text) → text[]`: unión de conjuntos en servidor, idempotente,
    crea la fila si no existe. Devuelve la lista combinada.
  - `reset_completed_tours() → void`: vacía la lista.
  - Ids válidos: `^[a-z0-9_]{1,64}$`.
- Cache local por usuario (`local` para sesión anónima), escrita ANTES de llamar al RPC.
- Al completar o saltar: añadir a la cache local, luego `mark_tour_completed`. Si el RPC falla,
  guardar la operación pendiente y reintentar en el próximo arranque (es idempotente).
- Al iniciar sesión: vaciar operaciones pendientes en orden, leer `completed_tours` y unir
  con la cache local; los ids locales que falten en servidor se suben con
  `mark_tour_completed`. Sin red: usar solo la cache local.
- Sesión anónima/local: solo cache local, nunca llama al servidor.
- Repetir (Ajustes ▸ «Ver recorridos de nuevo» / "Show tours again"): `reset_completed_tours`
  + limpiar la cache local. No lanza nada en el acto; cada recorrido vuelve a salir la próxima
  vez que el usuario llegue a su lugar. Un reset pendiente se envía antes de cualquier lectura.
- Efecto conocido: cada RPC adelanta `updated_at` de la fila; un cambio offline de la meta
  diaria fechado antes de ese momento pierde frente a él (misma regla LWW de siempre).

## Métricas

Mismos nombres y tags en ambas apps, por el pipeline existente:

| Métrica (count) | Cuándo | Tags |
|---|---|---|
| `tour_step_viewed` | Cada paso mostrado (también tras reanudar) | `tour`, `step`, `platform` |
| `tour_completed` | «Listo»/«Entendido», o el CTA de libro de muestra | `tour`, `step` (último visto), `platform` |
| `tour_skipped` | «Saltar», Escape, Atrás | `tour`, `step` (en el que saltó), `platform` |

Valores: `tour` ∈ {`library_v1`, `reader_v1`, `tip_first_highlight_v1`}; `step` ∈ {`1`..`4`};
`platform` ∈ {`android`, `desktop`}. Nada de ids de usuario ni de libro.

- Android: `SentryMetrics.count(name, tags)`. Hoy `requireAttrKeys` solo admite
  `DISCOVER_ATTR_KEYS`; hay que añadir un allowlist para `tour`, `step`, `platform`.
- Escritorio: `metricsStore.record({ name, count: 1, success: true, tags })`. Añadir los tres
  nombres a `MetricName`/`METRIC_NAMES` y `tour`/`step` a `TAG_DOMAINS`/`METRIC_TAG_KEYS`
  (`platform` ya existe).

Abandono por paso = `tour_step_viewed` del paso N − del paso N+1, por `tour` y `platform`.
