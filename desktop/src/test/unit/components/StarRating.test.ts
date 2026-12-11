import { fireEvent, render, screen } from '@testing-library/svelte';
import { describe, expect, it, vi } from 'vitest';
import { i18n } from '$lib/shared/i18n';
import StarRating from '$lib/shared/ui/forms/StarRating.svelte';

const valueText = (n: string) => `${n} de 5 estrellas`;

function setup(value: number | null) {
  const onChange = vi.fn();
  render(StarRating, { props: { value, onChange, label: 'Calificación', valueText } });
  return { onChange, slider: screen.getByRole('slider') };
}

const star = (n: number) => {
  const el = document.querySelector(`[data-star="${n}"]`) as HTMLElement;
  el.getBoundingClientRect = () => ({ left: 0, width: 20 }) as DOMRect;
  return el;
};
const left = { clientX: 4 };
const right = { clientX: 16 };

describe('StarRating', () => {
  it('exposes slider semantics', () => {
    const { slider } = setup(3);
    expect(slider).toHaveAttribute('aria-valuemin', '0');
    expect(slider).toHaveAttribute('aria-valuemax', '5');
    expect(slider).toHaveAttribute('aria-valuenow', '3');
    expect(slider).toHaveAttribute('aria-valuetext', '3 de 5 estrellas');
  });

  it('click on star N sets N', async () => {
    const { onChange } = setup(null);
    await fireEvent.click(star(4), right);
    expect(onChange).toHaveBeenCalledWith(4);
  });

  it('clicking the current value clears it', async () => {
    const { onChange } = setup(4);
    await fireEvent.click(star(4), right);
    expect(onChange).toHaveBeenCalledWith(null);
  });

  it('arrows change the value and Enter commits', async () => {
    const { onChange, slider } = setup(2);
    await fireEvent.keyDown(slider, { key: 'ArrowRight' });
    await fireEvent.keyDown(slider, { key: 'ArrowRight' });
    expect(slider).toHaveAttribute('aria-valuenow', '3');
    expect(onChange).not.toHaveBeenCalled();
    await fireEvent.keyDown(slider, { key: 'Enter' });
    expect(onChange).toHaveBeenCalledWith(3);
  });

  it('arrows stop at 0 and Space commits 0 as clear', async () => {
    const { onChange, slider } = setup(1);
    await fireEvent.keyDown(slider, { key: 'ArrowLeft' });
    await fireEvent.keyDown(slider, { key: 'ArrowLeft' });
    expect(slider).toHaveAttribute('aria-valuenow', '0');
    await fireEvent.keyDown(slider, { key: ' ' });
    expect(onChange).toHaveBeenCalledWith(null);
  });

  it('hover previews without committing', async () => {
    const { onChange } = setup(1);
    await fireEvent.mouseMove(star(5), right);
    expect(star(5).className).toContain('text-(--color-brand)');
    expect(onChange).not.toHaveBeenCalled();
  });

  it('left half of star N commits N-0.5, right half commits N', async () => {
    const { onChange } = setup(null);
    await fireEvent.click(star(4), left);
    expect(onChange).toHaveBeenLastCalledWith(3.5);
    await fireEvent.click(star(4), right);
    expect(onChange).toHaveBeenLastCalledWith(4);
  });

  it('clicking the half star that equals the value clears it', async () => {
    const { onChange } = setup(4.5);
    await fireEvent.click(star(5), left);
    expect(onChange).toHaveBeenCalledWith(null);
  });

  it('hover on the left half previews a half star', async () => {
    setup(null);
    await fireEvent.mouseMove(star(3), left);
    expect(document.querySelector('[data-half]')).not.toBeNull();
    expect(star(3).className).toContain('text-(--color-text-muted)');
    expect(star(2).className).toContain('text-(--color-brand)');
  });

  it('arrows step by 0.5, Home and End jump', async () => {
    const { onChange, slider } = setup(2);
    await fireEvent.keyDown(slider, { key: 'ArrowRight' });
    expect(slider).toHaveAttribute('aria-valuenow', '2.5');
    await fireEvent.keyDown(slider, { key: 'End' });
    expect(slider).toHaveAttribute('aria-valuenow', '5');
    await fireEvent.keyDown(slider, { key: 'Home' });
    expect(slider).toHaveAttribute('aria-valuenow', '0');
    await fireEvent.keyDown(slider, { key: 'ArrowRight' });
    await fireEvent.keyDown(slider, { key: 'Enter' });
    expect(onChange).toHaveBeenCalledWith(0.5);
  });

  it('badge and valuetext use the locale decimal separator', async () => {
    i18n.locale.set('es');
    const { slider } = setup(4.5);
    expect(slider).toHaveAttribute('aria-valuetext', '4,5 de 5 estrellas');
    expect(document.querySelector('[data-badge]')?.textContent).toBe('4,5/5');
  });

  it('badge uses a dot in English', async () => {
    i18n.locale.set('en');
    setup(4.5);
    expect(document.querySelector('[data-badge]')?.textContent).toBe('4.5/5');
    i18n.locale.set('es');
  });

  it('keyboard changes commit once after the debounce', async () => {
    vi.useFakeTimers();
    try {
      const { onChange, slider } = setup(4.5);
      await fireEvent.keyDown(slider, { key: 'ArrowLeft' });
      await fireEvent.keyDown(slider, { key: 'ArrowLeft' });
      expect(onChange).not.toHaveBeenCalled();
      vi.advanceTimersByTime(450);
      expect(onChange).toHaveBeenCalledTimes(1);
      expect(onChange).toHaveBeenCalledWith(3.5);
    } finally {
      vi.useRealTimers();
    }
  });

  it('blur flushes a pending keyboard change', async () => {
    const { onChange, slider } = setup(4.5);
    await fireEvent.keyDown(slider, { key: 'ArrowLeft' });
    await fireEvent.blur(slider);
    expect(onChange).toHaveBeenCalledTimes(1);
    expect(onChange).toHaveBeenCalledWith(4);
  });

  it('badge is out of layout flow so stars stay centered', () => {
    setup(null);
    const badge = document.querySelector('[data-badge]') as HTMLElement;
    expect(badge.className).toContain('absolute');
    expect(screen.getByRole('slider').className).toContain('relative');
  });
});
