import { render } from '@testing-library/svelte';
import { describe, expect, it, vi } from 'vitest';
import PdfSelectionOverlay from '$lib/features/reader/viewer-pdf/PdfSelectionOverlay.svelte';
import type { PersistedHighlight } from '$lib/features/reader/chrome/useHighlights.svelte';

const highlight = (overrides: Partial<PersistedHighlight> = {}): PersistedHighlight => ({
  id: 'hl-1',
  color: '#facc15',
  pageNumber: 4,
  rects: [
    { left: 12.5, top: 40, width: 210.75, height: 14 },
    { left: 12.5, top: 56, width: 80, height: 14 },
  ],
  cfi: null,
  text: 'sample',
  note: null,
  ...overrides,
});

const renderOverlay = (props: {
  persistedHighlights: PersistedHighlight[];
  currentPage?: number;
  scale?: number;
}) =>
  render(PdfSelectionOverlay, {
    persistedHighlights: props.persistedHighlights,
    currentPage: props.currentPage ?? 4,
    scale: props.scale ?? 2,
    activeHighlightId: null,
    onHighlightClick: vi.fn(),
  });

describe('PdfSelectionOverlay', () => {
  it('paints one box per persisted rect, scaled by the current zoom', () => {
    const { container } = renderOverlay({ persistedHighlights: [highlight()] });

    const boxes = Array.from(container.querySelectorAll<HTMLElement>('[role="button"]'));
    expect(boxes).toHaveLength(2);
    // rect.left * scale -> 12.5 * 2
    expect(boxes[0].style.left).toBe('25px');
    expect(boxes[0].style.top).toBe('80px');
    expect(boxes[0].style.width).toBe('421.5px');
    expect(boxes[0].style.height).toBe('28px');
    expect(boxes[1].style.top).toBe('112px');
    expect(boxes[1].style.width).toBe('160px');
  });

  it('paints nothing for a highlight on another page', () => {
    const { container } = renderOverlay({ persistedHighlights: [highlight()], currentPage: 5 });

    expect(container.querySelectorAll('[role="button"]')).toHaveLength(0);
  });

  it('paints nothing for a legacy highlight that loaded without geometry', () => {
    const { container } = renderOverlay({ persistedHighlights: [highlight({ rects: [] })] });

    expect(container.querySelectorAll('[role="button"]')).toHaveLength(0);
  });
});
