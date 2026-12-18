<script lang="ts">
  import type { HTMLInputAttributes } from 'svelte/elements';
  import Eye from 'lucide-svelte/icons/eye';
  import EyeOff from 'lucide-svelte/icons/eye-off';
  import type Mail from 'lucide-svelte/icons/mail';

  type Props = {
    id: string;
    label: string;
    icon: typeof Mail;
    value: string;
    type?: 'text' | 'email' | 'password';
    autocomplete: HTMLInputAttributes['autocomplete'];
    maxlength?: number;
    disabled?: boolean;
    /** Takes the focus when its view opens. */
    focusFirst?: boolean;
    hint?: string;
    error?: string | null;
    /** Names of the button that shows or hides a password. */
    reveal?: { show: string; hide: string };
  };

  let {
    id,
    label,
    icon: Icon,
    value = $bindable(),
    type = 'text',
    autocomplete,
    maxlength = 120,
    disabled = false,
    focusFirst = false,
    hint,
    error = null,
    reveal,
  }: Props = $props();

  let revealed = $state(false);
  const note = $derived(error ?? hint);
</script>

<div>
  <div
    class="welcome-field flex items-center gap-3 pr-2 pl-4.5"
    data-invalid={error ? '' : undefined}
  >
    <Icon class="size-5 shrink-0 text-(--welcome-ink-soft)" strokeWidth={1.8} aria-hidden="true" />
    <div class="relative min-w-0 flex-1">
      <input
        {id}
        type={type === 'password' && revealed ? 'text' : type}
        bind:value
        placeholder=" "
        {autocomplete}
        {maxlength}
        {disabled}
        spellcheck="false"
        autocapitalize="none"
        data-focus-first={focusFirst ? '' : undefined}
        aria-invalid={error ? 'true' : undefined}
        aria-describedby={note ? `${id}-note` : undefined}
        class="w-full px-0 pt-4.5 pb-1 disabled:opacity-60"
      />
      <label for={id} class="pointer-events-none absolute inset-y-0 left-0 flex items-center">
        {label}
      </label>
    </div>
    {#if reveal}
      <button
        type="button"
        class="welcome-quiet flex size-10 shrink-0 cursor-pointer items-center justify-center"
        aria-label={revealed ? reveal.hide : reveal.show}
        {disabled}
        onclick={() => (revealed = !revealed)}
      >
        {#if revealed}
          <EyeOff class="size-5" strokeWidth={1.8} aria-hidden="true" />
        {:else}
          <Eye class="size-5" strokeWidth={1.8} aria-hidden="true" />
        {/if}
      </button>
    {/if}
  </div>
  {#if note}
    <p id="{id}-note" class="m-0 mt-1.5 px-4.5 {error ? 'welcome-error' : 'welcome-small'}">
      {note}
    </p>
  {/if}
</div>
