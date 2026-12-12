export interface StartupTimer {
  mark(step: string): void;
  summary(): string;
}

export function createStartupTimer(now: () => number = () => performance.now()): StartupTimer {
  const start = now();
  let last = start;
  const steps: string[] = [];
  return {
    mark(step) {
      const t = now();
      steps.push(`${step}=${Math.round(t - last)}ms`);
      last = t;
    },
    summary() {
      return `startup: ${steps.join(' ')} total=${Math.round(now() - start)}ms`;
    },
  };
}
