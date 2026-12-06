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
  it('paints one box per persisted rect, converting contract CSS px to points at the current zoom', () => {
    const { container } = renderOverlay({ persistedHighlights: [highlight()] });

    const boxes = Array.from(container.querySelectorAll<HTMLElement>('[role="button"]'));
    expect(boxes).toHaveLength(2);
    // rect.left * 72/96 * scale -> 12.5 * 0.75 * 2
    expect(boxes[0].style.left).toBe('18.75px');
    expect(boxes[0].style.top).toBe('60px');
    expect(boxes[0].style.width).toBe('316.125px');
    expect(boxes[0].style.height).toBe('21px');
    expect(boxes[1].style.top).toBe('84px');
    expect(boxes[1].style.width).toBe('120px');
  });

  it('lands an Android rect on its PDF point position at scale 1 and 1.5', () => {
    // Android stores 96 x 48 CSS px for a word at (72pt, 36pt).
    const android = highlight({ rects: [{ left: 96, top: 48, width: 64, height: 16 }] });

    const atOne = renderOverlay({ persistedHighlights: [android], scale: 1 });
    const one = atOne.container.querySelector<HTMLElement>('[role="button"]')!;
    expect([one.style.left, one.style.top, one.style.width, one.style.height]).toEqual([
      '72px',
      '36px',
      '48px',
      '12px',
    ]);
    atOne.unmount();

    const atOneAndHalf = renderOverlay({ persistedHighlights: [android], scale: 1.5 });
    const box = atOneAndHalf.container.querySelector<HTMLElement>('[role="button"]')!;
    expect([box.style.left, box.style.top, box.style.width, box.style.height]).toEqual([
      '108px',
      '54px',
      '72px',
      '18px',
    ]);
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
