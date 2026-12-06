export type DictionaryMarkMode = 'box' | 'underline' | 'off';

export const DEFAULT_DICTIONARY_MARK_MODE: DictionaryMarkMode = 'box';

export const DICTIONARY_MARK_MODES: readonly DictionaryMarkMode[] = ['box', 'underline', 'off'];

const BOX_INFLATE_PX = 1;

export function parseDictionaryMarkMode(value: unknown): DictionaryMarkMode {
  return DICTIONARY_MARK_MODES.includes(value as DictionaryMarkMode)
    ? (value as DictionaryMarkMode)
    : DEFAULT_DICTIONARY_MARK_MODE;
}

export type MarkRect = { left: number; top: number; width: number; height: number };

export const DICTIONARY_MARK_BOX_CSS =
  'background:rgba(224,168,74,0.18);border:1px solid rgba(224,168,74,0.75);border-radius:4px;box-sizing:border-box;';
export const DICTIONARY_MARK_UNDERLINE_CSS =
  'border-bottom:2px dotted rgba(224,168,74,0.9);box-sizing:border-box;';
export const DICTIONARY_MARK_BASE_CSS = 'position:absolute;pointer-events:none;';

export function dictionaryMarkModeCss(mode: DictionaryMarkMode): string {
  if (mode === 'box') return DICTIONARY_MARK_BOX_CSS;
  if (mode === 'underline') return DICTIONARY_MARK_UNDERLINE_CSS;
  return '';
}

export function dictionaryMarkRect(mode: DictionaryMarkMode, rect: MarkRect): MarkRect {
  if (mode !== 'box') return rect;
  return {
    left: rect.left - BOX_INFLATE_PX,
    top: rect.top,
    width: rect.width + BOX_INFLATE_PX * 2,
    height: rect.height,
  };
}

export function dictionaryMarkStyle(mode: DictionaryMarkMode, rect: MarkRect): string | null {
  if (mode === 'off') return null;
  const r = dictionaryMarkRect(mode, rect);
  return `${DICTIONARY_MARK_BASE_CSS}${dictionaryMarkModeCss(mode)}left:${r.left}px;top:${r.top}px;width:${r.width}px;height:${r.height}px;`;
}
