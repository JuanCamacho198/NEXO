export const ASSETS_URL = 'https://trynexo.app/email';

export const FONT =
  "'Google Sans','Google Sans Text',Roboto,-apple-system,BlinkMacSystemFont,'Segoe UI',Helvetica,Arial,sans-serif";

export const light = {
  page: '#FFF1E6',
  card: '#FFFFFF',
  cardBorder: '#FBE0CC',
  ink: '#0D1D3B',
  muted: '#4F5B76',
  panel: '#FFF3EB',
  panelBorder: '#FFD0B0',
  accent: '#F26400',
  link: '#B34404',
};

export const dark = {
  page: '#17110D',
  card: '#241B15',
  cardBorder: '#3D2C20',
  ink: '#FFF6EC',
  muted: '#CDBBAD',
  panel: '#33231A',
  panelBorder: '#6B4022',
  accent: '#F97516',
  link: '#FFA968',
};

/**
 * Only Apple Mail and a few others honour this. Gmail recolours the light
 * palette by itself, so the inline colours must survive an inversion.
 */
export const darkModeCss = `
:root{color-scheme:light dark;supported-color-schemes:light dark}
a[x-apple-data-detectors]{color:inherit!important;text-decoration:none!important}
@media (prefers-color-scheme:dark){
.page{background-color:${dark.page}!important}
.card{background-color:${dark.card}!important;border-color:${dark.cardBorder}!important;box-shadow:none!important}
.panel{background-color:${dark.panel}!important;border-color:${dark.panelBorder}!important}
.ink{color:${dark.ink}!important}
.muted{color:${dark.muted}!important}
.link{color:${dark.link}!important}
.accent{background-color:${dark.accent}!important}
}`;
