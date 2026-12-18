<script lang="ts">
  type Props = {
    id: string;
    label: string;
    length: number;
    value: string;
    readonly?: boolean;
    invalid?: boolean;
    describedby?: string;
    /** Called when the last digit lands, typed or pasted. */
    onComplete: () => void;
  };

  let {
    id,
    label,
    length,
    value = $bindable(),
    readonly = false,
    invalid = false,
    describedby,
    onComplete,
  }: Props = $props();

  let input: HTMLInputElement | undefined = $state();
  let focused = $state(false);
  let range = $state({ start: 0, end: 0 });

  const boxes = $derived(Array.from({ length }, (_, index) => value[index] ?? ''));

  const onlyDigits = (text: string): string => text.replace(/\D/g, '');
  const isActive = (index: number): boolean =>
    focused && index >= range.start && index < Math.max(range.end, range.start + 1);

  function syncRange(): void {
    if (input) range = { start: input.selectionStart ?? 0, end: input.selectionEnd ?? 0 };
  }

  /** Selects the digit in that box, so typing replaces it; past the last digit it waits for the next one. */
  function moveTo(index: number): void {
    const start = Math.max(0, Math.min(index, value.length, length - 1));
    input?.setSelectionRange(start, Math.min(start + 1, value.length));
    syncRange();
  }

  function write(next: string): void {
    value = next.slice(0, length);
    // The caret can only be placed once the field holds the new text.
    if (input) input.value = value;
  }

  export function focus(): void {
    input?.focus({ preventScroll: true });
    moveTo(value.length);
  }

  function handleInput(event: Event & { currentTarget: HTMLInputElement }): void {
    const wasComplete = value.length === length;
    const field = event.currentTarget;
    const caret = onlyDigits(field.value.slice(0, field.selectionStart ?? undefined)).length;
    const shorter = onlyDigits(field.value).length < value.length;
    write(onlyDigits(field.value));
    if (shorter) {
      // A plain caret after deleting, so the next digit fills the gap.
      field.setSelectionRange(caret, caret);
      syncRange();
    } else {
      moveTo(caret);
    }
    if (!wasComplete && value.length === length) onComplete();
  }

  function handleBeforeInput(event: InputEvent): void {
    if (event.data && !/\d/.test(event.data)) event.preventDefault();
  }

  function handlePaste(event: ClipboardEvent): void {
    event.preventDefault();
    const digits = onlyDigits(event.clipboardData?.getData('text') ?? '');
    if (readonly || !digits) return;
    write(digits);
    moveTo(value.length);
    if (value.length === length) onComplete();
  }

  function handleKeydown(event: KeyboardEvent): void {
    if (event.shiftKey || event.ctrlKey || event.metaKey || event.altKey) return;
    const target = {
      ArrowLeft: range.start - 1,
      ArrowRight: range.start + 1,
      ArrowUp: 0,
      Home: 0,
      ArrowDown: value.length,
      End: value.length,
    }[event.key];
    if (target === undefined) return;
    event.preventDefault();
    moveTo(target);
  }

  function handleClick(event: MouseEvent & { currentTarget: HTMLInputElement }): void {
    const { left, width } = event.currentTarget.getBoundingClientRect();
    moveTo(width ? Math.floor(((event.clientX - left) / width) * length) : value.length);
  }
</script>

<!-- One real field over drawn boxes: paste, one-time-code autofill and screen readers see a plain input. -->
<div class="welcome-code relative" data-invalid={invalid ? '' : undefined}>
  <div class="flex gap-2" aria-hidden="true">
    {#each boxes as digit, index (index)}
      <span
        class="welcome-code-box flex min-w-0 flex-1 items-center justify-center"
        data-active={isActive(index) ? '' : undefined}
        data-filled={digit ? '' : undefined}
      >
        {#if digit}{digit}{:else if isActive(index) && !readonly}<span class="welcome-code-caret"
          ></span>{/if}
      </span>
    {/each}
  </div>
  <input
    bind:this={input}
    {id}
    type="text"
    inputmode="numeric"
    autocomplete="one-time-code"
    spellcheck="false"
    aria-label={label}
    aria-invalid={invalid ? 'true' : undefined}
    aria-describedby={describedby}
    {value}
    {readonly}
    data-focus-first
    class="absolute inset-0 size-full"
    oninput={handleInput}
    onbeforeinput={handleBeforeInput}
    onpaste={handlePaste}
    onkeydown={handleKeydown}
    onclick={handleClick}
    onselect={syncRange}
    onfocus={() => {
      focused = true;
      moveTo(value.length);
    }}
    onblur={() => (focused = false)}
  />
</div>
