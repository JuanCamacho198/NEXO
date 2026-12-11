const STORAGE_KEY = 'nexo:finishPrompted';

function readPrompted(): Set<string> {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    return new Set(raw ? (JSON.parse(raw) as string[]) : []);
  } catch {
    return new Set();
  }
}

export class FinishPromptState {
  bookId = $state<string | null>(null);

  onProgress(bookId: string, percentage: number): void {
    if (percentage < 100) return;
    const prompted = readPrompted();
    if (prompted.has(bookId)) return;
    prompted.add(bookId);
    try {
      localStorage.setItem(STORAGE_KEY, JSON.stringify([...prompted]));
    } catch {
      // Unpersisted flag only risks showing the prompt again next session.
    }
    this.bookId = bookId;
  }

  dismiss(): void {
    this.bookId = null;
  }
}

export const finishPrompt = new FinishPromptState();
