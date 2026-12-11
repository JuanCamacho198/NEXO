<script lang="ts">
  import X from 'lucide-svelte/icons/x';
  import StarRating from '$lib/shared/ui/forms/StarRating.svelte';
  import { bookUserState } from '$lib/shared/services/BookUserStateService.svelte';
  import { finishPrompt } from '$lib/shared/stores/FinishPromptState.svelte';
  import type { MessageKey } from '$lib/shared/i18n';

  type Props = { t: (key: MessageKey, params?: Record<string, string | number>) => string };
  let { t }: Props = $props();
</script>

{#if finishPrompt.bookId}
  {@const bookId = finishPrompt.bookId}
  <div
    role="status"
    class="fixed right-4 bottom-4 z-50 flex items-center gap-3 rounded-xl border border-(--color-border) bg-(--color-surface) px-4 py-3 shadow-lg"
  >
    <span class="text-sm text-(--color-primary)">{t('finish.prompt')}</span>
    <div class="mr-10">
      <StarRating
        value={bookUserState.states[bookId]?.rating ?? null}
        onChange={(n) => {
          void bookUserState.setRating(bookId, n);
          finishPrompt.dismiss();
        }}
        label={t('rating.label')}
        valueText={(n) => t('rating.valueText', { n })}
      />
    </div>
    <button
      type="button"
      class="rounded-full p-1 text-(--color-text-muted) hover:text-(--color-primary)"
      aria-label={t('finish.dismiss')}
      onclick={() => finishPrompt.dismiss()}><X size={14} aria-hidden="true" /></button
    >
  </div>
{/if}
