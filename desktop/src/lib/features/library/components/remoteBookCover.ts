/**
 * Deterministic warm typographic mini-cover palette for remote cloud books
 * that do not carry a cover image yet. Keeps the NEXO editorial warmth without
 * repeating the format badge inside the cover box.
 */

export interface RemoteCoverPalette {
  id: string;
  surfaceClass: string;
  inkClass: string;
  ruleClass: string;
  borderClass: string;
}

const WARM_COVER_PALETTES: readonly RemoteCoverPalette[] = [
  {
    id: 'terracotta',
    surfaceClass: 'bg-linear-to-br from-[#6b341c] via-[#4a2214] to-[#2c140c]',
    inkClass: 'text-[#fde8d2]',
    ruleClass: 'bg-[#f59e0b]/50',
    borderClass: 'border-[#f59e0b]/25',
  },
  {
    id: 'ochre',
    surfaceClass: 'bg-linear-to-br from-[#5d421d] via-[#3f2c13] to-[#261a0b]',
    inkClass: 'text-[#fbf0d5]',
    ruleClass: 'bg-[#fbbf24]/50',
    borderClass: 'border-[#fbbf24]/25',
  },
  {
    id: 'claret',
    surfaceClass: 'bg-linear-to-br from-[#612332] via-[#431823] to-[#270e15]',
    inkClass: 'text-[#fce2e7]',
    ruleClass: 'bg-[#fb7185]/50',
    borderClass: 'border-[#fb7185]/25',
  },
  {
    id: 'olive',
    surfaceClass: 'bg-linear-to-br from-[#2d4838] via-[#1f3328] to-[#132019]',
    inkClass: 'text-[#e2f2e7]',
    ruleClass: 'bg-[#6ee7b7]/45',
    borderClass: 'border-[#6ee7b7]/20',
  },
  {
    id: 'walnut',
    surfaceClass: 'bg-linear-to-br from-[#4e3424] via-[#362318] to-[#20150e]',
    inkClass: 'text-[#f5e6d8]',
    ruleClass: 'bg-[#fdba74]/50',
    borderClass: 'border-[#fdba74]/25',
  },
  {
    id: 'dusk',
    surfaceClass: 'bg-linear-to-br from-[#343c56] via-[#242a3e] to-[#161a28]',
    inkClass: 'text-[#e8ecf8]',
    ruleClass: 'bg-[#fb923c]/50',
    borderClass: 'border-[#fb923c]/25',
  },
];

function hashTitle(title: string): number {
  const normalized = title.trim().toLowerCase();
  let hash = 2166136261;
  for (let i = 0; i < normalized.length; i += 1) {
    hash ^= normalized.charCodeAt(i);
    hash = Math.imul(hash, 16777619);
  }
  return hash >>> 0;
}

/** Deterministic warm cover palette derived from the book's title. */
export function getRemoteCoverPalette(title: string): RemoteCoverPalette {
  const idx = hashTitle(title) % WARM_COVER_PALETTES.length;
  return WARM_COVER_PALETTES[idx];
}

/** First readable letter or digit from a title for the typographic monogram. */
export function getRemoteCoverInitial(title: string): string {
  const trimmed = title.trim();
  if (!trimmed) return 'N';
  const match = trimmed.match(/[\p{L}\p{N}]/u);
  return (match?.[0] ?? trimmed[0]).toUpperCase();
}
