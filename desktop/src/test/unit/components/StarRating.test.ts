import { fireEvent, render, screen } from '@testing-library/svelte';
import { describe, expect, it, vi } from 'vitest';
import StarRating from '$lib/shared/ui/forms/StarRating.svelte';

const valueText = (n: number) => `${n} de 5 estrellas`;

function setup(value: number | null) {
  const onChange = vi.fn();
  render(StarRating, { props: { value, onChange, label: 'Calificación', valueText } });
  return { onChange, slider: screen.getByRole('slider') };
}

const star = (n: number) => document.querySelector(`[data-star="${n}"]`) as HTMLElement;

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
    await fireEvent.click(star(4));
    expect(onChange).toHaveBeenCalledWith(4);
  });

  it('clicking the current value clears it', async () => {
    const { onChange } = setup(4);
    await fireEvent.click(star(4));
    expect(onChange).toHaveBeenCalledWith(null);
  });

  it('arrows change the value and Enter commits', async () => {
    const { onChange, slider } = setup(2);
    await fireEvent.keyDown(slider, { key: 'ArrowRight' });
    await fireEvent.keyDown(slider, { key: 'ArrowRight' });
    expect(slider).toHaveAttribute('aria-valuenow', '4');
    expect(onChange).not.toHaveBeenCalled();
    await fireEvent.keyDown(slider, { key: 'Enter' });
    expect(onChange).toHaveBeenCalledWith(4);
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
    await fireEvent.mouseOver(star(5));
    expect(star(5).className).toContain('text-(--color-brand)');
    expect(onChange).not.toHaveBeenCalled();
  });
});
