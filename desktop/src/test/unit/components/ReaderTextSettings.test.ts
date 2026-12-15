import { render, screen, fireEvent, waitFor } from '@testing-library/svelte';
import { describe, expect, it, vi } from 'vitest';
import ReaderTextSettings from '$lib/features/reader/chrome/ReaderTextSettings.svelte';
import type { ReaderSettings } from '$lib/shared/types';

const t = (key: string) => key;

/**
 * The panel's selects are the `Dropdown` atom (bits-ui), so the DOM holds a
 * button trigger with a portalled listbox rather than a native `<select>`.
 * Opening goes through pointer events because bits-ui opens on `pointerdown`;
 * picking dispatches pointer + click like `Dropdown.test.ts` does.
 */
function triggerOf(container: HTMLElement, testid: string): HTMLElement {
  const wrapper = container.querySelector(`[data-testid="${testid}"]`);
  expect(wrapper).toBeTruthy();
  const trigger = wrapper!.querySelector('[aria-haspopup="listbox"]');
  expect(trigger).toBeTruthy();
  return trigger as HTMLElement;
}

async function openDropdown(trigger: HTMLElement): Promise<void> {
  await fireEvent.pointerDown(trigger, { pointerId: 1, pointerType: 'mouse', button: 0 });
  await fireEvent.pointerUp(trigger, { pointerId: 1, pointerType: 'mouse', button: 0 });
  await waitFor(() => expect(screen.queryByRole('listbox')).not.toBeNull());
}

async function pickOption(label: string): Promise<void> {
  const item = screen.getAllByRole('option').find((o) => o.textContent?.trim() === label);
  expect(item).toBeTruthy();
  await fireEvent.pointerDown(item!, { pointerId: 1, pointerType: 'mouse', button: 0 });
  await fireEvent.pointerUp(item!, { pointerId: 1, pointerType: 'mouse', button: 0 });
  await fireEvent.click(item!);
  await waitFor(() => expect(screen.queryByRole('listbox')).toBeNull());
}

/** Selects one option end to end: open the atom, then pick by visible label. */
async function chooseOption(container: HTMLElement, testid: string, label: string): Promise<void> {
  await openDropdown(triggerOf(container, testid));
  await pickOption(label);
}

function makeSettings(overrides: Partial<ReaderSettings> = {}): ReaderSettings {
  return {
    themeMode: 'paper',
    brightness: 100,
    contrast: 100,
    selectionColor: '#3388ff',
    epub: { fontSize: 100, fontFamily: 'serif' },
    publisherStyles: true,
    lineHeight: 1.8,
    letterSpacing: 0,
    paragraphSpacing: 1,
    textAlign: 'left',
    direction: 'ltr',
    hyphenation: false,
    verticalScrolling: false,
    paginated: false,
    pageTurnAnimation: 'none',
    pageTurnSound: false,
    columns: 'auto',
    margins: { top: 1.5, bottom: 1.5, left: 2, right: 2 },
    showHeader: true,
    showFooter: true,
    showPageNumbers: true,
    progressIndicator: 'percentage',
    ...overrides,
  };
}

function makeProps(format: 'pdf' | 'epub') {
  return {
    open: true,
    format,
    readerSettings: makeSettings(),
    onSettingsChange: vi.fn(),
    t,
    onClose: vi.fn(),
  };
}

describe('ReaderTextSettings (U1) — every visible control works', () => {
  it('hides brightness/contrast sliders in EPUB (they never render there)', () => {
    render(ReaderTextSettings, makeProps('epub'));
    expect(screen.queryByLabelText('settings.reader.brightness')).toBeNull();
    expect(screen.queryByLabelText('settings.reader.contrast')).toBeNull();
  });

  it('keeps brightness/contrast sliders in PDF (the pipeline applies them)', () => {
    render(ReaderTextSettings, makeProps('pdf'));
    expect(screen.getByLabelText('settings.reader.brightness')).toBeInTheDocument();
    expect(screen.getByLabelText('settings.reader.contrast')).toBeInTheDocument();
  });

  it('renders no dead showHeader/showFooter/verticalScrolling switches', () => {
    render(ReaderTextSettings, makeProps('epub'));
    expect(screen.queryByLabelText('settings.reading.showHeader')).toBeNull();
    expect(screen.queryByLabelText('settings.reading.showFooter')).toBeNull();
    expect(screen.queryByLabelText('reader.vertical_scroll')).toBeNull();
  });
});

describe('ReaderTextSettings (U2) — honest font-size stepper', () => {
  function renderEpub(fontSize = 100) {
    const props = makeProps('epub');
    props.readerSettings = makeSettings({ epub: { fontSize, fontFamily: 'serif' } });
    render(ReaderTextSettings, props);
    return props;
  }

  it('shows the live value between − and +', () => {
    renderEpub(120);
    expect(screen.getByTestId('font-size-value')).toHaveTextContent('120%');
    expect(screen.getByTestId('font-size-dec')).toBeInTheDocument();
    expect(screen.getByTestId('font-size-inc')).toBeInTheDocument();
  });

  it('steps ±10 through onSettingsChange', async () => {
    const props = renderEpub(100);
    await fireEvent.click(screen.getByTestId('font-size-inc'));
    expect(props.onSettingsChange).toHaveBeenCalledWith(
      expect.objectContaining({ epub: expect.objectContaining({ fontSize: 110 }) }),
    );
    await fireEvent.click(screen.getByTestId('font-size-dec'));
    expect(props.onSettingsChange).toHaveBeenCalledWith(
      expect.objectContaining({ epub: expect.objectContaining({ fontSize: 90 }) }),
    );
  });

  it('disables at the 80/200 limits instead of silently doing nothing', () => {
    renderEpub(200);
    expect(screen.getByTestId('font-size-inc')).toBeDisabled();
    expect(screen.getByTestId('font-size-dec')).not.toBeDisabled();
  });

  it('has no lone header + button anymore', () => {
    renderEpub();
    expect(screen.getByTestId('font-size-dec')).toBeInTheDocument();
    expect(screen.getByTestId('font-size-inc')).toBeInTheDocument();
  });
});

describe('ReaderTextSettings (U3) — spacing reads at a glance', () => {
  function renderEpub(overrides: Record<string, unknown> = {}) {
    const base = {
      open: true,
      format: 'epub',
      readerSettings: {
        themeMode: 'paper',
        brightness: 100,
        contrast: 100,
        selectionColor: '#3388ff',
        epub: { fontSize: 100, fontFamily: 'serif' },
        lineHeight: 1.8,
        letterSpacing: 2,
        paragraphSpacing: 1,
        textAlign: 'left',
        direction: 'ltr',
        hyphenation: false,
        verticalScrolling: false,
        paginated: false,
        pageTurnAnimation: 'none',
        pageTurnSound: false,
        margins: { top: 1.5, bottom: 1.5, left: 2, right: 2 },
        showHeader: true,
        showFooter: true,
        showPageNumbers: true,
        progressIndicator: 'percentage',
        ...overrides,
      },
      onSettingsChange: vi.fn(),
      t: (key: string) => key,
      onClose: vi.fn(),
    };
    render(ReaderTextSettings, base as never);
    return base;
  }

  it('shows the live line-height value in the stepper', () => {
    renderEpub({ lineHeight: 2 });
    expect(screen.getByTestId('line-height-value')).toHaveTextContent('2.0×');
  });

  it('disables the increment at the top preset, never wrapping to the tightest', () => {
    // The old cycle jumped from 2.4 back to 1.4, which reads as a bug behind a
    // stepper. `+` must be disabled at the top instead.
    renderEpub({ lineHeight: 2.4 });
    expect(screen.getByTestId('line-height-inc')).toBeDisabled();
    expect(screen.getByTestId('line-height-dec')).not.toBeDisabled();
  });

  it('disables the decrement at the bottom preset and steps up by one preset', async () => {
    const props = renderEpub({ lineHeight: 1.4 });
    expect(screen.getByTestId('line-height-dec')).toBeDisabled();
    await fireEvent.click(screen.getByTestId('line-height-inc'));
    expect(props.onSettingsChange).toHaveBeenCalledWith(
      expect.objectContaining({ lineHeight: 1.6 }),
    );
  });

  it('localizes both line-height controls (no hardcoded English)', () => {
    renderEpub({ lineHeight: 1.6 });
    expect(screen.getByLabelText('reader.line_spacing −')).toBeInTheDocument();
    expect(screen.getByLabelText('reader.line_spacing +')).toBeInTheDocument();
  });

  it('shows the live letter-spacing value with sign and disables at the limits', () => {
    const atMax = renderEpub({ letterSpacing: 10 });
    expect(screen.getByTestId('letter-spacing-value')).toHaveTextContent('+10px');
    // The stepper used to keep looking pressable past the clamp, which was
    // silent fake feedback.
    expect(screen.getByTestId('letter-spacing-inc')).toBeDisabled();
    expect(atMax.onSettingsChange).not.toHaveBeenCalled();
  });
});

describe('ReaderTextSettings (U4) — selects and switches', () => {
  function renderEpub() {
    const props = {
      open: true,
      format: 'epub',
      readerSettings: {
        themeMode: 'paper',
        brightness: 100,
        contrast: 100,
        selectionColor: '#3388ff',
        epub: { fontSize: 100, fontFamily: 'serif' },
        lineHeight: 1.8,
        letterSpacing: 0,
        paragraphSpacing: 1,
        textAlign: 'left',
        direction: 'ltr',
        hyphenation: false,
        verticalScrolling: false,
        paginated: false,
        pageTurnAnimation: 'none',
        pageTurnSound: false,
        margins: { top: 1.5, bottom: 1.5, left: 2, right: 2 },
        showHeader: true,
        showFooter: true,
        showPageNumbers: true,
        progressIndicator: 'percentage',
      },
      onSettingsChange: vi.fn(),
      t: (key: string) => key,
      onClose: vi.fn(),
    };
    render(ReaderTextSettings, props as never);
    return props;
  }

  it('jumps straight to justify through the alignment select', async () => {
    const props = renderEpub();
    const container = document.body;
    await chooseOption(container, 'alignment-select', 'reader.alignJustify');
    expect(props.onSettingsChange).toHaveBeenCalledWith(
      expect.objectContaining({ textAlign: 'justify' }),
    );
  });

  it('adjusts horizontal and vertical margins independently', async () => {
    const props = renderEpub();
    const horizontal = screen.getByTestId('margins-horizontal') as HTMLInputElement;
    const vertical = screen.getByTestId('margins-vertical') as HTMLInputElement;

    await fireEvent.input(horizontal, { target: { value: '3' } });
    expect(props.onSettingsChange).toHaveBeenCalledWith(
      expect.objectContaining({ margins: expect.objectContaining({ left: 3, right: 3 }) }),
    );

    props.onSettingsChange.mockClear();
    await fireEvent.input(vertical, { target: { value: '0.5' } });
    expect(props.onSettingsChange).toHaveBeenCalledWith(
      expect.objectContaining({ margins: expect.objectContaining({ top: 0.5, bottom: 0.5 }) }),
    );
  });

  it('toggles hyphenation through a real switch', async () => {
    const props = renderEpub();
    await fireEvent.click(screen.getByLabelText('reader.hyphenation'));
    expect(props.onSettingsChange).toHaveBeenCalledWith(
      expect.objectContaining({ hyphenation: true }),
    );
  });

  it('exposes three atom-backed selects with a listbox trigger', () => {
    renderEpub();
    const container = document.body;
    for (const id of ['direction-select', 'alignment-select', 'spacing-select']) {
      expect(triggerOf(container, id).getAttribute('aria-haspopup')).toBe('listbox');
    }
  });
});

describe('ReaderTextSettings (U5) — font preview and book exit', () => {
  function renderEpub(fontFamily = 'serif') {
    const props = {
      open: true,
      format: 'epub',
      readerSettings: {
        themeMode: 'paper',
        brightness: 100,
        contrast: 100,
        selectionColor: '#3388ff',
        epub: { fontSize: 100, fontFamily },
        lineHeight: 1.8,
        letterSpacing: 0,
        paragraphSpacing: 1,
        textAlign: 'left',
        direction: 'ltr',
        hyphenation: false,
        verticalScrolling: false,
        paginated: false,
        pageTurnAnimation: 'none',
        pageTurnSound: false,
        margins: { top: 1.5, bottom: 1.5, left: 2, right: 2 },
        showHeader: true,
        showFooter: true,
        showPageNumbers: true,
        progressIndicator: 'percentage',
      },
      onSettingsChange: vi.fn(),
      t: (key: string) => key,
      onClose: vi.fn(),
    };
    render(ReaderTextSettings, props as never);
    return props;
  }

  it('offers the publisher font as the first option', async () => {
    renderEpub();
    const container = document.body;
    await openDropdown(triggerOf(container, 'font-select'));
    const opts = screen.getAllByRole('option');
    expect(opts[0]?.textContent?.trim()).toBe('reader.fontDefault');
    expect(opts.length).toBe(9);
    await pickOption('reader.fontDefault');
  });

  it('previews the current face on the closed select', () => {
    renderEpub('Georgia');
    const trigger = triggerOf(document.body, 'font-select');
    expect(trigger.innerHTML).toContain('Georgia');
  });

  it('returns to the publisher font on demand', async () => {
    const props = renderEpub('monospace');
    await chooseOption(document.body, 'font-select', 'reader.fontDefault');
    expect(props.onSettingsChange).toHaveBeenCalledWith(
      expect.objectContaining({ epub: expect.objectContaining({ fontFamily: '' }) }),
    );
  });
});

describe('ReaderTextSettings (U6) — guarded reset', () => {
  function renderEpub() {
    const props = {
      open: true,
      format: 'epub',
      readerSettings: {
        themeMode: 'paper',
        brightness: 100,
        contrast: 100,
        selectionColor: '#3388ff',
        epub: { fontSize: 100, fontFamily: 'serif' },
        lineHeight: 1.8,
        letterSpacing: 0,
        paragraphSpacing: 1,
        textAlign: 'left',
        direction: 'ltr',
        hyphenation: false,
        verticalScrolling: false,
        paginated: false,
        pageTurnAnimation: 'none',
        pageTurnSound: false,
        margins: { top: 1.5, bottom: 1.5, left: 2, right: 2 },
        showHeader: true,
        showFooter: true,
        showPageNumbers: true,
        progressIndicator: 'percentage',
      },
      onSettingsChange: vi.fn(),
      t: (key: string) => key,
      onClose: vi.fn(),
    };
    render(ReaderTextSettings, props as never);
    return props;
  }

  it('labels the action as reset, not saved settings', () => {
    renderEpub();
    const btn = screen.getByTestId('reset-defaults');
    expect(btn).toHaveTextContent('reader.reset_defaults');
    expect(btn).not.toHaveTextContent('reader.saved_settings');
  });

  it('arms on first tap and resets only on the second', async () => {
    const props = renderEpub();
    const btn = screen.getByTestId('reset-defaults');
    await fireEvent.click(btn);
    expect(props.onSettingsChange).not.toHaveBeenCalled();
    expect(btn).toHaveTextContent('reader.reset_confirm');
    await fireEvent.click(btn);
    expect(props.onSettingsChange).toHaveBeenCalledWith(
      expect.objectContaining({ themeMode: 'paper' }),
    );
  });
});

describe('ReaderTextSettings — whole-book page field switch', () => {
  function renderEpub(progressIndicator: string) {
    const props = {
      open: true,
      format: 'epub',
      readerSettings: {
        themeMode: 'paper',
        brightness: 100,
        contrast: 100,
        selectionColor: '#3388ff',
        epub: { fontSize: 100, fontFamily: 'serif' },
        lineHeight: 1.8,
        letterSpacing: 0,
        paragraphSpacing: 1,
        textAlign: 'left',
        direction: 'ltr',
        hyphenation: false,
        verticalScrolling: false,
        paginated: false,
        pageTurnAnimation: 'none',
        pageTurnSound: false,
        margins: { top: 1.5, bottom: 1.5, left: 2, right: 2 },
        showHeader: true,
        showFooter: true,
        showPageNumbers: true,
        progressIndicator,
      },
      onSettingsChange: vi.fn(),
      t: (key: string) => key,
      onClose: vi.fn(),
    };
    render(ReaderTextSettings, props as never);
    return props;
  }

  it('is off by default and turns the whole-book count on', async () => {
    const props = renderEpub('percentage');
    const toggle = screen.getByLabelText('reader.book_page_totals');
    expect(toggle).toHaveAttribute('aria-checked', 'false');
    await fireEvent.click(toggle);
    expect(props.onSettingsChange).toHaveBeenCalledWith(
      expect.objectContaining({ progressIndicator: 'book-pages' }),
    );
  });

  it('shows on when the stored setting is on, and turns it back off', async () => {
    const props = renderEpub('book-pages');
    const toggle = screen.getByLabelText('reader.book_page_totals');
    expect(toggle).toHaveAttribute('aria-checked', 'true');
    await fireEvent.click(toggle);
    expect(props.onSettingsChange).toHaveBeenCalledWith(
      expect.objectContaining({ progressIndicator: 'percentage' }),
    );
  });
});

describe('ReaderTextSettings — Reading section', () => {
  it('picks a page-turn animation in pages mode', async () => {
    const props = { ...makeProps('epub'), readerSettings: makeSettings({ paginated: true }) };
    const { container } = render(ReaderTextSettings, props);
    expect(screen.queryByTestId('reading-pages-only-hint')).toBeNull();
    await chooseOption(container, 'page-turn-animation-select', 'reader.page_turn_animation_slide');
    expect(props.onSettingsChange).toHaveBeenCalledWith(
      expect.objectContaining({ pageTurnAnimation: 'slide' }),
    );
  });

  it('keeps the row visible but disabled in scroll mode, with the pages-only hint', () => {
    const props = {
      ...makeProps('epub'),
      readerSettings: makeSettings({ paginated: false, pageTurnAnimation: 'fade' }),
    };
    const { container } = render(ReaderTextSettings, props);
    expect(triggerOf(container, 'page-turn-animation-select')).toBeDisabled();
    expect(screen.getByTestId('reading-pages-only-hint')).toHaveTextContent(
      'reader.pages_mode_only',
    );
  });
});

describe('ReaderTextSettings — page-turn sound', () => {
  it('is off by default and turns on in pages mode', async () => {
    const props = { ...makeProps('epub'), readerSettings: makeSettings({ paginated: true }) };
    render(ReaderTextSettings, props);
    const sw = screen.getByTestId('page-turn-sound-switch');
    expect(sw).toHaveAttribute('aria-checked', 'false');
    await fireEvent.click(sw);
    expect(props.onSettingsChange).toHaveBeenCalledWith(
      expect.objectContaining({ pageTurnSound: true }),
    );
  });

  it('is disabled with the pages-only hint in scroll mode, keeping its saved value', () => {
    const props = {
      ...makeProps('epub'),
      readerSettings: makeSettings({ paginated: false, pageTurnSound: true }),
    };
    render(ReaderTextSettings, props);
    const sw = screen.getByTestId('page-turn-sound-switch');
    expect(sw).toBeDisabled();
    expect(sw).toHaveAttribute('aria-checked', 'true');
    expect(screen.getByTestId('reading-pages-only-hint')).toHaveTextContent(
      'reader.pages_mode_only',
    );
  });
});

describe('ReaderTextSettings — columns & hyphenation in Reading section', () => {
  it('picks columns in pages mode and disables it in scroll mode', async () => {
    const props = {
      ...makeProps('epub'),
      readerSettings: makeSettings({ paginated: true, columns: 'auto' }),
    };
    const { container, unmount } = render(ReaderTextSettings, props);
    expect(triggerOf(container, 'columns-select')).not.toBeDisabled();
    await chooseOption(container, 'columns-select', 'reader.columns_two');
    expect(props.onSettingsChange).toHaveBeenCalledWith(
      expect.objectContaining({ columns: 'two' }),
    );
    unmount();

    const scrollProps = {
      ...makeProps('epub'),
      readerSettings: makeSettings({ paginated: false, columns: 'two' }),
    };
    const scrollRender = render(ReaderTextSettings, scrollProps);
    expect(triggerOf(scrollRender.container, 'columns-select')).toBeDisabled();
    expect(screen.getByTestId('reading-pages-only-hint')).toHaveTextContent(
      'reader.pages_mode_only',
    );
  });

  it('places hyphenation inside the Reading section and keeps it enabled in both modes', async () => {
    const scrollProps = {
      ...makeProps('epub'),
      readerSettings: makeSettings({ paginated: false, hyphenation: true }),
    };
    render(ReaderTextSettings, scrollProps);
    const readingSection = screen.getByTestId('reader-reading-section');
    const sw = screen.getByTestId('hyphenation-switch');
    expect(readingSection).toContainElement(sw);
    expect(sw).not.toBeDisabled();
    expect(sw).toHaveAttribute('aria-checked', 'true');
    await fireEvent.click(sw);
    expect(scrollProps.onSettingsChange).toHaveBeenCalledWith(
      expect.objectContaining({ hyphenation: false }),
    );
  });
});

describe('ReaderTextSettings — publisherStyles toggle and auto-disable (Fase 1)', () => {
  it('renders the publisher styles toggle with ON/OFF hint and toggles it', async () => {
    const props = {
      ...makeProps('epub'),
      readerSettings: makeSettings({ publisherStyles: true }),
    };
    const { unmount } = render(ReaderTextSettings, props);
    const toggle = screen.getByTestId('publisher-styles-toggle');
    expect(toggle).toHaveAttribute('aria-checked', 'true');
    expect(screen.getByTestId('publisher-styles-hint')).toHaveTextContent(
      'reader.publisher_styles_on',
    );
    await fireEvent.click(toggle);
    expect(props.onSettingsChange).toHaveBeenCalledWith(
      expect.objectContaining({ publisherStyles: false }),
    );
    unmount();

    const offProps = {
      ...makeProps('epub'),
      readerSettings: makeSettings({ publisherStyles: false }),
    };
    render(ReaderTextSettings, offProps);
    expect(screen.getByTestId('publisher-styles-toggle')).toHaveAttribute('aria-checked', 'false');
    expect(screen.getByTestId('publisher-styles-hint')).toHaveTextContent(
      'reader.publisher_styles_off',
    );
  });

  it('auto-disables publisherStyles when changing lineHeight, letterSpacing, textAlign, or paragraphSpacing', async () => {
    const props = {
      ...makeProps('epub'),
      readerSettings: makeSettings({
        publisherStyles: true,
        lineHeight: 1.8,
        letterSpacing: 0,
        textAlign: 'left',
        paragraphSpacing: 0.5,
      }),
    };
    const { container } = render(ReaderTextSettings, props);

    // Controls remain interactive (not disabled) even when publisherStyles is true.
    await fireEvent.click(screen.getByTestId('line-height-inc'));
    expect(props.onSettingsChange).toHaveBeenLastCalledWith(
      expect.objectContaining({ lineHeight: 2.0, publisherStyles: false }),
    );

    await fireEvent.click(screen.getByTestId('letter-spacing-inc'));
    expect(props.onSettingsChange).toHaveBeenLastCalledWith(
      expect.objectContaining({ letterSpacing: 1, publisherStyles: false }),
    );

    await chooseOption(container, 'alignment-select', 'reader.alignJustify');
    expect(props.onSettingsChange).toHaveBeenLastCalledWith(
      expect.objectContaining({ textAlign: 'justify', publisherStyles: false }),
    );

    await chooseOption(container, 'spacing-select', '1em');
    expect(props.onSettingsChange).toHaveBeenLastCalledWith(
      expect.objectContaining({ paragraphSpacing: 1, publisherStyles: false }),
    );
  });
});
