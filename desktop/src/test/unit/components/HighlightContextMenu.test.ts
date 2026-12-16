import { render, fireEvent } from '@testing-library/svelte';
import { describe, expect, it, vi } from 'vitest';
import HighlightContextMenu from '$lib/features/reader/highlight/HighlightContextMenu.svelte';

const t = (key: string, params?: Record<string, string | number>) => {
  const translations: Record<string, string> = {
    'highlight.contextMenuAriaLabel': 'Highlight actions',
    'highlight.changeColor': 'Change color',
    'highlight.colors': 'Colors',
    'highlight.selectColor': 'Select {{color}} highlight',
    'highlight.color.yellow': 'Yellow',
    'highlight.color.green': 'Green',
    'highlight.color.blue': 'Blue',
    'highlight.color.orange': 'Orange',
    'highlight.color.red': 'Red',
    'highlight.customColor': 'Custom color',
    'reader.copiar': 'Copy',
    'reader.share': 'Share',
    'highlight.tag': 'Tag',
    'highlight.note': 'Note',
    'reader.eliminar_destacado': 'Delete highlight',
    'reader.translate': 'Translate',
    'reader.define': 'Define',
    'reader.dismissTranslation': 'Close translation',
    'reader.dismissDefinition': 'Close definition',
  };
  let value = translations[key] ?? key;
  if (params) {
    for (const [paramKey, paramValue] of Object.entries(params)) {
      value = value.replace(`{{${paramKey}}}`, String(paramValue));
    }
  }
  return value;
};

describe('HighlightContextMenu', () => {
  it('renders the change color trigger and action buttons', () => {
    const { getByLabelText, getByText } = render(HighlightContextMenu, {
      highlightId: 'hl-1',
      position: { x: 100, y: 100 },
      assignedTags: [],
      onCopy: () => undefined,
      onTag: () => undefined,
      onNote: () => undefined,
      onDelete: () => undefined,
      onClose: () => undefined,
      t,
    });

    expect(getByLabelText('Change color')).toBeTruthy();
    expect(getByText('Copy')).toBeTruthy();
    expect(getByText('Tag')).toBeTruthy();
    expect(getByText('Note')).toBeTruthy();
    expect(getByText('Delete highlight')).toBeTruthy();
  });

  // One click shows the five colours in place; a second picks one.
  it('opens the palette in place and picks a colour', async () => {
    const onSelectColor = vi.fn();
    const { getByLabelText, queryByLabelText } = render(HighlightContextMenu, {
      highlightId: 'hl-1',
      position: { x: 100, y: 100 },
      currentColor: '#FACC15',
      assignedTags: [],
      onSelectColor,
      onCopy: () => undefined,
      onTag: () => undefined,
      onNote: () => undefined,
      onDelete: () => undefined,
      onClose: () => undefined,
      t,
    });

    expect(queryByLabelText('Select Green highlight')).toBeNull();
    await fireEvent.click(getByLabelText('Change color'));
    await fireEvent.click(getByLabelText('Select Green highlight'));
    expect(onSelectColor).toHaveBeenCalledOnce();
    // The palette folds back to the single swatch after a pick.
    expect(queryByLabelText('Select Green highlight')).toBeNull();
  });

  it('fires onCopy and closes menu', async () => {
    const onCopy = vi.fn();
    const onClose = vi.fn();
    // Use the Copy button by its aria-label. The visible "Copy" text only
    // lives in an opacity-0 tooltip span (not clickable), so getByText
    // targets the wrong element. getByLabelText resolves to the actual
    // <button> with onclick={handleCopyClick}.
    const { getByLabelText } = render(HighlightContextMenu, {
      highlightId: 'hl-1',
      position: { x: 100, y: 100 },
      assignedTags: [],
      onCopy,
      onTag: () => undefined,
      onNote: () => undefined,
      onDelete: () => undefined,
      onClose,
      t,
    });

    await fireEvent.click(getByLabelText('Copy'));
    expect(onCopy).toHaveBeenCalled();
    expect(onClose).toHaveBeenCalled();
  });

  it('closes on Escape key', async () => {
    const onClose = vi.fn();
    const { container } = render(HighlightContextMenu, {
      highlightId: 'hl-1',
      position: { x: 100, y: 100 },
      assignedTags: [],
      onCopy: () => undefined,
      onTag: () => undefined,
      onNote: () => undefined,
      onDelete: () => undefined,
      onClose,
      t,
    });

    const menu = container.querySelector('[role="menu"]');
    await fireEvent.keyDown(menu!, { key: 'Escape' });
    expect(onClose).toHaveBeenCalled();
  });

  // The highlight menu offers the same lookups as the selection toolbar, in
  // the same connected panel.
  it('looks up the highlighted text and moves between translation and definition', async () => {
    const onTranslate = vi.fn(async () => ({
      status: 'ok' as const,
      text: 'hola',
      source: 'en',
      target: 'es',
      sourceOrigin: 'book' as const,
    }));
    const onDefine = vi.fn(async () => ({
      word: 'hello',
      definitions: [{ text: 'a greeting', partOfSpeech: null }],
      source: 'native' as const,
      attribution: 'Wiktionary',
    }));
    const { getByLabelText, getByTestId, findByText } = render(HighlightContextMenu, {
      props: {
        highlightId: 'hl-1',
        position: { x: 100, y: 100 },
        text: 'hello',
        assignedTags: [],
        onTranslate,
        onDefine,
        onCopy: () => undefined,
        onTag: () => undefined,
        onNote: () => undefined,
        onDelete: () => undefined,
        onClose: () => undefined,
        t,
      },
    });

    await fireEvent.click(getByLabelText('Translate'));
    expect(await findByText('hola')).toBeTruthy();
    await fireEvent.click(getByTestId('lookup-tab-define'));
    expect(await findByText('a greeting')).toBeTruthy();
    expect(onTranslate).toHaveBeenCalledOnce();
    expect(onDefine).toHaveBeenCalledOnce();
  });

  it('hides the lookups when the host gives no lookup handlers', () => {
    const { queryByLabelText } = render(HighlightContextMenu, {
      highlightId: 'hl-1',
      position: { x: 100, y: 100 },
      assignedTags: [],
      onCopy: () => undefined,
      onTag: () => undefined,
      onNote: () => undefined,
      onDelete: () => undefined,
      onClose: () => undefined,
      t,
    });
    expect(queryByLabelText('Translate')).toBeNull();
    expect(queryByLabelText('Define')).toBeNull();
  });

  it('renders Share action when onShare is provided, invokes it and closes menu, and widens width', async () => {
    const onShare = vi.fn();
    const onClose = vi.fn();
    const { container, getByLabelText } = render(HighlightContextMenu, {
      highlightId: 'hl-1',
      position: { x: 100, y: 100 },
      assignedTags: [],
      onCopy: () => undefined,
      onShare,
      onTag: () => undefined,
      onNote: () => undefined,
      onDelete: () => undefined,
      onClose,
      t,
    });

    const menu = container.querySelector('[role="menu"]') as HTMLElement;
    const width = Number(/width:\s*(\d+)px/.exec(menu.getAttribute('style') ?? '')?.[1]);
    // Base width without onShare/onShareQuote is 204px; adding Share widens it so nothing clips.
    expect(width).toBeGreaterThan(204);

    await fireEvent.click(getByLabelText('Share'));
    expect(onShare).toHaveBeenCalledOnce();
    expect(onClose).toHaveBeenCalledOnce();
  });
});
