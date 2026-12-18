import { mkdir, writeFile } from 'node:fs/promises';
import { render } from 'react-email';
import { CodeEmail } from './CodeEmail';
import { copy, type EmailKind, type Locale } from './copy';

const OUT = new URL('../compiled/', import.meta.url);

/**
 * React escapes the quotes inside `{{ }}`, so the components receive plain
 * markers and the Go actions are written into the finished HTML.
 */
const MARKERS = { NEXOTOKENMARKER: '{{ .Token }}', NEXOEMAILMARKER: '{{ .Email }}' };

function bilingual(es: string, en: string): string {
  return `{{ if eq .Data.locale "en" }}${en}{{ else }}${es}{{ end }}`;
}

async function renderLocale(kind: EmailKind, locale: Locale): Promise<string> {
  const html = await render(
    <CodeEmail
      locale={locale}
      copy={copy[kind][locale]}
      code="NEXOTOKENMARKER"
      email="NEXOEMAILMARKER"
    />,
  );
  // Supabase parses templates with Go's html/template, which drops HTML
  // comments anyway; removing them here keeps the pasted file equal to the sent one.
  const bare = html
    .replace(/<!--[\s\S]*?-->/g, '')
    // <Preview> fills <title> with the preheader; the subject describes the email better.
    .replace(/<title>[^<]*<\/title>/, `<title>${copy[kind][locale].subject}</title>`);
  return Object.entries(MARKERS).reduce(
    (out, [marker, action]) => out.replaceAll(marker, action),
    bare,
  );
}

await mkdir(OUT, { recursive: true });
for (const kind of Object.keys(copy) as EmailKind[]) {
  const html = bilingual(await renderLocale(kind, 'es'), await renderLocale(kind, 'en'));
  const subject = bilingual(copy[kind].es.subject, copy[kind].en.subject);
  await writeFile(new URL(`${kind}.html`, OUT), `${html}\n`);
  await writeFile(new URL(`${kind}.subject.txt`, OUT), `${subject}\n`);
  console.log(`${kind}: ${(Buffer.byteLength(html) / 1024).toFixed(1)} KB`);
}
