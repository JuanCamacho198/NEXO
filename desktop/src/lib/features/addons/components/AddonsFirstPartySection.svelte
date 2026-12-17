<script lang="ts">
  import { FIRST_PARTY_BUILTINS } from '../firstPartySources';
  import type { MessageKey } from '$lib/shared/i18n';

  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
  };

  let { t }: Props = $props();
</script>

<!--
  AddonsFirstPartySection — read-only first-party list. No install/uninstall
  affordance, no registry access: it renders the static first-party model only.
  Consent and capability badges do not belong here.
-->
<section class="flex flex-col gap-3">
  <div class="flex flex-col gap-1">
    <div class="flex min-h-9 items-center">
      <h2 class="m-0 text-base font-semibold text-(--color-primary)">
        {t('addons.firstParty.title')}
      </h2>
    </div>
    <p class="m-0 text-sm text-(--color-text-muted)">{t('addons.firstParty.readOnly')}</p>
  </div>
  <ul class="m-0 flex list-none flex-col divide-y divide-(--color-edge) p-0">
    {#each FIRST_PARTY_BUILTINS as source (source.sourceId)}
      <li class="py-2">
        <p class="m-0 truncate text-sm font-medium text-(--color-primary)">{source.name}</p>
      </li>
    {/each}
  </ul>
</section>
