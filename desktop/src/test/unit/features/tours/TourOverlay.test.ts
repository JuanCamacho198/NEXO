import { fireEvent, render, screen } from '@testing-library/svelte';
import { tick } from 'svelte';
import { afterEach, describe, expect, it, vi } from 'vitest';
import TourOverlay from '$lib/features/tours/TourOverlay.svelte';

function mount(extra: Record<string, unknown> = {}) {
  const onNext = vi.fn();
  const onSkip = vi.fn();
  const onExtra = vi.fn();
  const target = document.createElement('button');
  target.dataset.tour = 'library-import';
  document.body.appendChild(target);
  render(TourOverlay, {
    targetId: 'library-import',
    title: 'Empieza tu biblioteca',
    body: 'Haz clic en «Importar libro».',
    stepIndex: 0,
    stepCount: 2,
    stepLabel: '1 de 2',
    nextLabel: 'Siguiente',
    skipLabel: 'Saltar',
    extraLabel: 'Probar con un libro gratis',
    onNext,
    onSkip,
    onExtra,
    ...extra,
  });
  return { onNext, onSkip, onExtra };
}

afterEach(() => {
  document.querySelectorAll('[data-tour]').forEach((el) => el.remove());
});

describe('TourOverlay', () => {
  it('renders the bubble as a labelled dialog with a live announcement', () => {
    mount();
    const dialog = screen.getByRole('dialog');
    expect(dialog.getAttribute('aria-labelledby')).toBe('tour-bubble-title');
    expect(
      screen.getByText('1 de 2. Empieza tu biblioteca. Haz clic en «Importar libro».'),
    ).toBeTruthy();
  });

  it('Escape skips', async () => {
    const { onSkip, onNext } = mount();
    await fireEvent.keyDown(window, { key: 'Escape' });
    expect(onSkip).toHaveBeenCalledTimes(1);
    expect(onNext).not.toHaveBeenCalled();
  });

  it('Enter advances, and focus starts on the primary button', async () => {
    const { onNext } = mount();
    await tick();
    await tick();
    expect(document.activeElement?.textContent?.trim()).toBe('Siguiente');
    await fireEvent.keyDown(window, { key: 'Enter' });
    expect(onNext).toHaveBeenCalledTimes(1);
  });

  it('Enter on Skip does not also advance', async () => {
    const { onNext } = mount();
    screen.getByRole('button', { name: 'Saltar' }).focus();
    await fireEvent.keyDown(window, { key: 'Enter' });
    expect(onNext).not.toHaveBeenCalled();
  });

  it('Tab stays inside the bubble', async () => {
    mount();
    await tick();
    await tick();
    const primary = screen.getByRole('button', { name: 'Siguiente' });
    primary.focus();
    await fireEvent.keyDown(window, { key: 'Tab' });
    expect(document.activeElement?.textContent?.trim()).toBe('Probar con un libro gratis');
  });

  it('the extra action calls its handler', async () => {
    const { onExtra } = mount();
    await fireEvent.click(screen.getByRole('button', { name: 'Probar con un libro gratis' }));
    expect(onExtra).toHaveBeenCalledTimes(1);
  });
});
