# Correos de la cuenta de NEXO

Supabase envía estos correos (por SMTP a través de Resend, desde `trynexo.app`).
Cada uno lleva un código de 6 dígitos que se escribe en la app. No llevan enlace de confirmación.

## Qué va en cada plantilla

En Supabase: **Authentication > Email Templates**.

| Plantilla de Supabase | Cuerpo                         | Asunto                                |
| --------------------- | ------------------------------ | ------------------------------------- |
| Confirm sign up       | `compiled/confirm-signup.html` | `compiled/confirm-signup.subject.txt` |
| Reset password        | `compiled/reset-password.html` | `compiled/reset-password.subject.txt` |

| Correo          | Asunto en español                            | Asunto en inglés                       |
| --------------- | -------------------------------------------- | -------------------------------------- |
| Confirm sign up | Tu código para entrar en NEXO                | Your code to sign in to NEXO           |
| Reset password  | Tu código para cambiar la contraseña de NEXO | Your code to change your NEXO password |

## Pasos

1. Publica las imágenes: `nexo-web/public/email/*.png` tiene que estar en `https://trynexo.app/email/`.
   `nexo-web` se despliega con una etiqueta `nexo-web-v*` o con una versión nueva de la app.
   Comprueba que `https://trynexo.app/email/nexo-mark.png` abre.
2. Publica primero las apps que piden el código. Las versiones que esperan un enlace dejan de
   poder activar cuentas y cambiar contraseñas en cuanto se pegan estas plantillas.
3. En Supabase, en el proveedor **Email**, comprueba que el código tiene 6 dígitos
   (Email OTP length) y mira cuánto dura (Email OTP expiration). El correo solo dice «caduca pronto».
4. Copia el contenido completo de cada archivo `.html` y `.subject.txt` en su plantilla y guarda.
5. Crea una cuenta de prueba y pide un cambio de contraseña para ver los dos correos.

## Idioma

Cada archivo lleva los dos idiomas: `{{ if eq .Data.locale "en" }}`inglés`{{ else }}`español`{{ end }}`.
Quien recibe el correo solo recibe el suyo.

- La app manda `locale` en los metadatos al crear la cuenta. Tiene que ser texto y exactamente `en`
  para inglés (`en-US` sale en español). Sin `locale`, español.
- Si `locale` no es texto (por ejemplo, un número), la plantilla falla y el correo no sale.

## Cambiar algo

Los textos están en `src/copy.ts`, los colores en `src/theme.ts` y el diseño en `src/CodeEmail.tsx`.
No edites `compiled/` a mano.

```bash
cd supabase/templates
bun install
bun run render       # genera compiled/ y lo comprueba
bun src/images.ts    # solo si cambia el marcador o el libro (necesita `bun install` en nexo-web)
```

Dos límites de Supabase: borra los comentarios HTML (los condicionales de Outlook
`<!--[if mso]>` no sirven) y solo envía la versión HTML, sin texto plano.

El marcador y el libro son fondos CSS y «NEXO» es texto. Así el modo oscuro de Gmail cambia el color
de las letras, y con las imágenes bloqueadas queda solo «NEXO», sin marcos rotos. Outlook para Windows
no pinta fondos CSS: ahí siempre se ve solo «NEXO».
