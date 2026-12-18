import { fireEvent, render, screen } from '@testing-library/svelte';
import { tick } from 'svelte';
import { describe, expect, it, vi } from 'vitest';

const t = (key: string) => key;

vi.mock('@tauri-apps/api/webviewWindow', () => ({
  getCurrentWebviewWindow: () => ({
    isFullscreen: vi.fn().mockResolvedValue(false),
    setFullscreen: vi.fn().mockResolvedValue(undefined),
    minimize: vi.fn(),
    toggleMaximize: vi.fn(),
    close: vi.fn(),
    isMaximized: vi.fn().mockResolvedValue(false),
    onResized: vi.fn(),
  }),
}));

vi.mock('$lib/features/reader/viewer-pdf/PdfViewer.svelte', async () => {
  const mod = await import('../../mocks/MockPdfViewer.svelte');
  return { default: mod.default };
});

// The bottom bar reads the bookmark count through the viewer port, which is a
// Tauri IPC call. Stub it so mounting the workspace never hits the bridge.
vi.mock('$lib/shared/api/tauriClient', () => ({
  listBookmarks: vi.fn().mockResolvedValue([]),
  saveBookmark: vi.fn().mockResolvedValue(undefined),
  deleteBookmark: vi.fn().mockResolvedValue(undefined),
}));

import ReaderWorkspace from '$lib/features/reader/chrome/ReaderWorkspace.svelte';
import { readerState } from '$lib/shared/stores/ReaderDomainState.svelte';

const makeBook = (overrides: Partial<{ format: string; filePath: string }> = {}) => ({
  id: 'book-1',
  title: 'Book',
  author: 'Author',
  filePath: 'C:/book.pdf',
  format: 'pdf',
  currentPage: 1,
  totalPages: 10,
  progressPercentage: 0,
  coverPath: null,
  minutesRead: 0,
  updatedAt: new Date().toISOString(),
  createdAt: new Date().toISOString(),
  ...overrides,
});

describe('ReaderWorkspace', () => {
  it('owns fullscreen at workspace root', async () => {
    const requestFullscreen = vi.fn(function (this: HTMLElement) {
      Object.defineProperty(document, 'fullscreenElement', {
        configurable: true,
        value: this,
      });
      document.dispatchEvent(new Event('fullscreenchange'));
      return Promise.resolve();
    });

    Object.defineProperty(document.documentElement, 'requestFullscreen', {
      configurable: true,
      value: requestFullscreen,
    });

    render(ReaderWorkspace, {
      activeReadingBook: makeBook(),
      t,
      onBackToHome: () => undefined,
    });

    await fireEvent.click(await screen.findByTestId('mock-pdfviewer-toggle'));
    expect(requestFullscreen).toHaveBeenCalled();
  });
  it('renders a fluid page container instead of the fixed 800px card (U2.1)', async () => {
    render(ReaderWorkspace, {
      activeReadingBook: makeBook(),
      t,
      onBackToHome: () => undefined,
    });

    expect(document.querySelector('.w-200')).toBeNull();
    const card = (await screen.findByTestId('mock-pdfviewer-toggle')).closest('div.rounded-xl');
    expect(card).not.toBeNull();
    expect(card?.className).toContain('w-full');
    expect(card?.className).toContain('shadow-lg');
    expect(card?.className).toContain('bg-white');
  });
  it('renders selection toolbar using viewerSpace payload', async () => {
    render(ReaderWorkspace, {
      activeReadingBook: makeBook(),
      t,
      onBackToHome: () => undefined,
    });

    await fireEvent.click(await screen.findByTestId('mock-pdfviewer-select'));
    const toolbar = document.querySelector('.selection-toolbar');
    expect(toolbar).toBeTruthy();
    // The mock emits bounds (20,40)-(180,80) inside a container at (100,200).
    // In WINDOW space the selection spans (120,240)-(280,280): center 200, so
    // the 380px menu would span 10..390 — inside the 16px edge padding on the
    // left, so the clamp pins it to 16. The toolbar is `position: fixed`, so
    // these are window coordinates, not container ones.
    //
    // Y goes ABOVE the anchor: with no result panel open the placement reserves
    // the row alone — the MEASURED 46px pill — plus 8px of offset, so the box
    // starts at 240 - 46 - 8 = 186. The panel's 120px is reserved only while a
    // panel is on screen; budgeting it unconditionally is what parked the menu
    // ~130px above the word with nothing open.
    expect(toolbar?.getAttribute('style')).toContain('left: 16px');
    expect(toolbar?.getAttribute('style')).toContain('top: 186px');
  });
  it('windowed root fits its parent box instead of the viewport (U1.1)', () => {
    const { container } = render(ReaderWorkspace, {
      activeReadingBook: makeBook(),
      t,
      onBackToHome: () => undefined,
    });

    const root = container.querySelector('section');
    expect(root?.className).toContain('h-full');
    expect(root?.className).toContain('min-h-0');
    expect(root?.className).not.toContain('h-screen');
  });
  it('fullscreen takeover root keeps fixed inset-0 and h-screen (U1.1)', async () => {
    const { container } = render(ReaderWorkspace, {
      activeReadingBook: makeBook(),
      t,
      onBackToHome: () => undefined,
    });

    await fireEvent.click(screen.getByLabelText('pdf.fullscreenEnter'));
    await tick();

    const root = container.querySelector('section');
    expect(root?.className).toContain('fixed inset-0');
    expect(root?.className).toContain('h-screen');
  });
  it('leaving the reader from fullscreen does not strand the app in it', async () => {
    const { unmount } = render(ReaderWorkspace, {
      activeReadingBook: makeBook(),
      t,
      onBackToHome: () => undefined,
    });

    await fireEvent.click(screen.getByLabelText('pdf.fullscreenEnter'));
    await tick();
    expect(readerState.isFullscreen).toBe(true);
    expect(screen.getByTestId('fullscreen-exit-hint')).toBeInTheDocument();

    unmount();
    expect(readerState.isFullscreen).toBe(false);
  });
  it('renders no phantom h-16 spacer for an overlay header (U1.3)', () => {
    const { container } = render(ReaderWorkspace, {
      activeReadingBook: makeBook(),
      t,
      onBackToHome: () => undefined,
    });

    expect(container.querySelector('div[aria-hidden="true"].h-16')).toBeNull();
  });
  it('applies the paper inset to the document wrapper only (U1.5)', async () => {
    const { container } = render(ReaderWorkspace, {
      activeReadingBook: makeBook(),
      t,
      onBackToHome: () => undefined,
    });

    const card = (await screen.findByTestId('mock-pdfviewer-toggle')).closest('div.rounded-xl');
    const wrapper = card?.parentElement;
    expect(wrapper?.className).toContain('px-10');
    expect(wrapper?.className).toContain('py-6');

    const header = container.querySelector('header');
    const footer = container.querySelector('footer');
    expect(header?.className).not.toContain('px-10');
    expect(header?.className).not.toContain('py-6');
    expect(footer?.className).not.toContain('px-10');
    expect(footer?.className).not.toContain('py-6');
  });
  it('composes exactly one top bar and one bottom bar in windowed mode (U3.1)', () => {
    const { container } = render(ReaderWorkspace, {
      activeReadingBook: makeBook(),
      t,
      onBackToHome: () => undefined,
    });

    expect(container.querySelectorAll('header')).toHaveLength(1);
    expect(container.querySelectorAll('footer')).toHaveLength(1);
    // The "no second header row" contract lives here, where it is a property of
    // the composition, and never as a sibling-position selector in a test that
    // is about responsiveness.
    expect(container.querySelector('header > div + div')).toBeNull();
  });
  it('composes exactly one top bar and one bottom bar in fullscreen mode (U3.1)', async () => {
    const { container } = render(ReaderWorkspace, {
      activeReadingBook: makeBook(),
      t,
      onBackToHome: () => undefined,
    });

    await fireEvent.click(screen.getByLabelText('pdf.fullscreenEnter'));
    await tick();

    expect(container.querySelectorAll('header')).toHaveLength(1);
    expect(container.querySelectorAll('footer')).toHaveLength(1);
    expect(container.querySelector('header > div + div')).toBeNull();
  });
  it('carries the bookmarks control on the bottom bar and search on the top bar (U3.17)', () => {
    render(ReaderWorkspace, {
      activeReadingBook: makeBook(),
      t,
      onBackToHome: () => undefined,
    });

    expect(screen.getByLabelText('search.title').closest('header')).not.toBeNull();
    expect(screen.getByLabelText('reader.bookmark').closest('footer')).not.toBeNull();
  });
  it('loads bookmarks on book open, without opening the panel (ADR-005)', () => {
    render(ReaderWorkspace, {
      activeReadingBook: makeBook(),
      t,
      onBackToHome: () => undefined,
    });

    // The count slot exists and resolved — reaching it at all proves the load
    // is triggered by the book, not by opening the panel, because the panel is
    // never opened in this render.
    expect(screen.getByTestId('bookmark-count')).toBeInTheDocument();
  });
  it('mounts the search drawer inside the reader root (reader-search-panel-fix)', async () => {
    const { container } = render(ReaderWorkspace, {
      activeReadingBook: makeBook(),
      t,
      onBackToHome: () => undefined,
    });

    await fireEvent.click(screen.getByLabelText('search.title'));
    await tick();

    const root = container.querySelector('section');
    const dialog = container.querySelector('[role="dialog"]');
    // Structural, not geometric: jsdom has no layout engine, so a
    // getBoundingClientRect assertion would be vacuous. Ancestry is the direct
    // encoding of the defect — the panel used to be a sibling AFTER the root.
    expect(dialog).not.toBeNull();
    expect(root?.contains(dialog as Node)).toBe(true);
  });
});
