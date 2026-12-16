import { fireEvent, render, screen } from '@testing-library/svelte';
import { describe, expect, it, vi } from 'vitest';
import HomeWelcome from '$lib/features/home/components/HomeWelcome.svelte';

const t = (key: string): string => key;

describe('HomeWelcome', () => {
  it('renders title, body and both actions', async () => {
    const onImport = vi.fn();
    const onOpenSample = vi.fn();
    render(HomeWelcome, { t, onImport, onOpenSample });

    expect(screen.getByText('home.welcome.title')).toBeInTheDocument();
    expect(screen.getByText('home.welcome.body')).toBeInTheDocument();
    await fireEvent.click(screen.getByRole('button', { name: 'home.welcome.import' }));
    await fireEvent.click(screen.getByRole('button', { name: 'home.welcome.sample' }));
    expect(onImport).toHaveBeenCalledOnce();
    expect(onOpenSample).toHaveBeenCalledOnce();
  });
});
