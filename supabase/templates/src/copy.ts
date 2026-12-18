export type Locale = 'es' | 'en';
export type EmailKind = 'confirm-signup' | 'reset-password';

export interface EmailCopy {
  subject: string;
  preheader: string;
  title: string;
  instruction: string;
  expiry: string;
  notYouQuestion: string;
  notYouAnswer: string;
  neverShare: string;
  sentToBefore: string;
  sentToAfter: string;
}

export const footer = {
  es: {
    site: { label: 'trynexo.app', href: 'https://trynexo.app/' },
    privacy: { label: 'Privacidad', href: 'https://trynexo.app/privacidad/' },
    terms: { label: 'Términos', href: 'https://trynexo.app/terminos/' },
  },
  en: {
    site: { label: 'trynexo.app', href: 'https://trynexo.app/en/' },
    privacy: { label: 'Privacy', href: 'https://trynexo.app/en/privacidad/' },
    terms: { label: 'Terms', href: 'https://trynexo.app/en/terminos/' },
  },
} as const;

const shared = {
  es: {
    expiry: 'Caduca pronto y solo funciona una vez.',
    neverShare:
      'No compartas este código con nadie. Nunca te lo pediremos por teléfono ni por mensaje.',
  },
  en: {
    expiry: 'It expires soon and works only once.',
    neverShare: 'Don’t share this code with anyone. We will never ask for it by phone or message.',
  },
};

export const copy: Record<EmailKind, Record<Locale, EmailCopy>> = {
  'confirm-signup': {
    es: {
      ...shared.es,
      subject: 'Tu código para entrar en NEXO',
      preheader: 'Escríbelo en la app para activar tu cuenta.',
      title: 'Tu código para entrar en NEXO',
      instruction: 'Abre NEXO y escríbelo en la pantalla “Revisa tu correo”.',
      notYouQuestion: '¿No creaste una cuenta?',
      notYouAnswer: 'Ignora este correo. Sin el código, la cuenta no se activa.',
      sentToBefore: 'Enviado a ',
      sentToAfter: ' porque alguien usó esta dirección para crear una cuenta en NEXO.',
    },
    en: {
      ...shared.en,
      subject: 'Your code to sign in to NEXO',
      preheader: 'Type it in the app to activate your account.',
      title: 'Your code to sign in to NEXO',
      instruction: 'Open NEXO and type it on the “Check your email” screen.',
      notYouQuestion: 'Didn’t create an account?',
      notYouAnswer: 'Ignore this email. Without the code, the account is not activated.',
      sentToBefore: 'Sent to ',
      sentToAfter: ' because someone used this address to create a NEXO account.',
    },
  },
  'reset-password': {
    es: {
      ...shared.es,
      subject: 'Tu código para cambiar la contraseña de NEXO',
      preheader: 'Escríbelo en la app para elegir una contraseña nueva.',
      title: 'Tu código para cambiar la contraseña',
      instruction:
        'Escríbelo en la pantalla “Revisa tu correo” de NEXO. Después eliges una contraseña nueva.',
      notYouQuestion: '¿No lo pediste?',
      notYouAnswer: 'Ignora este correo. Tu contraseña no cambia.',
      sentToBefore: 'Enviado a ',
      sentToAfter: ' porque alguien pidió cambiar la contraseña de esta cuenta de NEXO.',
    },
    en: {
      ...shared.en,
      subject: 'Your code to change your NEXO password',
      preheader: 'Type it in the app to choose a new password.',
      title: 'Your code to change your password',
      instruction:
        'Type it on the “Check your email” screen in NEXO. Then you choose a new password.',
      notYouQuestion: 'Didn’t ask for this?',
      notYouAnswer: 'Ignore this email. Your password doesn’t change.',
      sentToBefore: 'Sent to ',
      sentToAfter: ' because someone asked to change the password of this NEXO account.',
    },
  },
};
