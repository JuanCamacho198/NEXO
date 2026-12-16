class ReaderTourSignals {
  contentReady = $state(false);
  highlightSaved = $state(false);

  reset(): void {
    this.contentReady = false;
    this.highlightSaved = false;
  }
}

export const readerTourSignals = new ReaderTourSignals();
