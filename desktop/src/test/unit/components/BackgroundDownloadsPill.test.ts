import { render, screen } from '@testing-library/svelte';
import { describe, expect, it } from 'vitest';
import BackgroundDownloadsPill from '$lib/shared/ui/feedback/BackgroundDownloadsPill.svelte';

const t = (key: string, params?: Record<string, string | number>): string => {
  if (key === 'downloads.pillSingleProgress') {
    return `Descargando ${params?.title} · ${params?.percent}%`;
  }
  if (key === 'downloads.pillSingle') {
    return `Descargando ${params?.title}…`;
  }
  if (key === 'downloads.pillImporting') {
    return `Importando ${params?.title}…`;
  }
  if (key === 'downloads.pillExtraCount') {
    return `+${params?.count} más`;
  }
  return key;
};

describe('BackgroundDownloadsPill', () => {
  it('renders nothing when there are no active downloads', () => {
    render(BackgroundDownloadsPill, {
      props: { t, items: [] },
    });
    expect(screen.queryByTestId('background-downloads-pill')).not.toBeInTheDocument();
  });

  it('shows title and percentage for an active download with progress bar', () => {
    render(BackgroundDownloadsPill, {
      props: {
        t,
        items: [{ id: 'discover:1', title: 'Moby Dick', status: 'downloading', percent: 45 }],
      },
    });

    expect(screen.getByTestId('background-downloads-pill')).toBeInTheDocument();
    expect(screen.getByTestId('background-downloads-pill-label')).toHaveTextContent(
      'Descargando Moby Dick · 45%',
    );
    expect(screen.getByRole('progressbar')).toHaveAttribute('aria-valuenow', '45');
    expect(screen.queryByTestId('background-downloads-pill-extra')).not.toBeInTheDocument();
  });

  it('shows extra count badge when multiple downloads are active and omits progressbar when indeterminate', () => {
    render(BackgroundDownloadsPill, {
      props: {
        t,
        items: [
          { id: 'drive:1', title: 'Dune', status: 'downloading', percent: null },
          { id: 'discover:2', title: 'Foundation', status: 'importing', percent: 100 },
        ],
      },
    });

    expect(screen.getByTestId('background-downloads-pill-label')).toHaveTextContent(
      'Descargando Dune…',
    );
    expect(screen.getByTestId('background-downloads-pill-extra')).toHaveTextContent('+1 más');
    expect(screen.queryByRole('progressbar')).not.toBeInTheDocument();
  });
});
