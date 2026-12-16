<script lang="ts">
  import Plus from 'lucide-svelte/icons/plus';
  import Pencil from 'lucide-svelte/icons/pencil';
  import Trash2 from 'lucide-svelte/icons/trash-2';
  import X from 'lucide-svelte/icons/x';
  import { bookUserState } from '$lib/shared/services/BookUserStateService.svelte';
  import type { MessageKey } from '$lib/shared/i18n';

  type Props = {
    bookId: string;
    initialIds: number[];
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
  };
  let { bookId, initialIds, t }: Props = $props();

  let memberIds = $state<number[]>([]);
  let picking = $state(false);
  let newName = $state('');
  let renamingId = $state<number | null>(null);
  let renameValue = $state('');
  let renameError = $state(false);

  $effect(() => {
    memberIds = [...initialIds];
    picking = false;
    newName = '';
    renamingId = null;
    void bookUserState.refreshCollections().then(() => bookUserState.refreshMemberships());
  });

  $effect(() => {
    const synced = bookUserState.membershipIds?.[bookId];
    if (bookUserState.membershipIds) memberIds = [...(synced ?? [])];
  });

  const userCollections = $derived(bookUserState.collections.filter((c) => !c.isSystem));
  const memberChips = $derived(userCollections.filter((c) => memberIds.includes(c.id)));
  const available = $derived(userCollections.filter((c) => !memberIds.includes(c.id)));

  async function add(collectionId: number): Promise<void> {
    await bookUserState.addBookToCollection(bookId, collectionId);
    memberIds = [...memberIds, collectionId];
    picking = false;
  }

  async function remove(collectionId: number): Promise<void> {
    await bookUserState.removeBookFromCollection(bookId, collectionId);
    memberIds = memberIds.filter((id) => id !== collectionId);
  }

  function startRename(collectionId: number, name: string): void {
    renamingId = collectionId;
    renameValue = name;
    renameError = false;
  }

  async function commitRename(): Promise<void> {
    if (renamingId === null) return;
    const name = renameValue.trim();
    const duplicate = userCollections.some(
      (c) => c.id !== renamingId && c.name.toLowerCase() === name.toLowerCase(),
    );
    if (name.length < 1 || name.length > 80 || duplicate) {
      renameError = true;
      return;
    }
    await bookUserState.renameCollection(renamingId, name);
    renamingId = null;
  }

  async function removeCollection(collectionId: number, name: string): Promise<void> {
    if (!confirm(t('shelf.deleteCollectionConfirm' as MessageKey, { name }))) return;
    await bookUserState.deleteCollection(collectionId);
    memberIds = memberIds.filter((id) => id !== collectionId);
  }

  async function createAndAdd(): Promise<void> {
    const name = newName.trim();
    if (!name) return;
    const created = await bookUserState.createCollection(name);
    newName = '';
    await add(created.id);
  }
</script>

<section class="space-y-2" aria-label={t('shelf.collections' as MessageKey)}>
  <h3 class="text-sm font-semibold text-(--color-primary)">
    {t('shelf.collections' as MessageKey)}
  </h3>
  <div class="flex flex-wrap items-center gap-1.5">
    {#each memberChips as collection (collection.id)}
      <span
        class="inline-flex items-center gap-1 rounded-md border border-(--color-primary)/15 bg-(--color-primary)/8 py-0.5 pr-1 pl-2 text-xs font-medium text-(--color-primary)"
        >{collection.name}<button
          type="button"
          class="rounded p-0.5 hover:bg-(--color-primary)/15"
          aria-label={t('shelf.removeFromCollection' as MessageKey, { name: collection.name })}
          onclick={() => remove(collection.id)}
          ><X size={14} strokeWidth={1.8} aria-hidden="true" /></button
        ></span
      >
    {/each}
    <button
      type="button"
      class="inline-flex items-center gap-1 rounded-md border border-dashed border-(--color-border) px-2 py-0.5 text-xs text-(--color-text-muted) hover:border-(--color-primary)/40 hover:text-(--color-primary)"
      aria-expanded={picking}
      onclick={() => (picking = !picking)}
      ><Plus size={14} strokeWidth={1.8} aria-hidden="true" />{t(
        'shelf.addToCollection' as MessageKey,
      )}</button
    >
  </div>
  {#if picking}
    <div
      class="space-y-2 rounded-lg border border-(--color-border) bg-(--color-surface-subtle) p-2"
    >
      {#if available.length > 0}
        <ul class="flex flex-wrap gap-1.5">
          {#each available as collection (collection.id)}
            <li>
              <button
                type="button"
                class="rounded-md border border-(--color-border) px-2 py-0.5 text-xs text-(--color-text-muted) hover:text-(--color-primary)"
                onclick={() => add(collection.id)}>{collection.name}</button
              >
            </li>
          {/each}
        </ul>
      {/if}
      {#if userCollections.length > 0}
        <ul class="space-y-1 border-t border-(--color-border) pt-2">
          {#each userCollections as collection (collection.id)}
            <li class="flex items-center gap-1 text-xs">
              {#if renamingId === collection.id}
                <form
                  class="flex min-w-0 flex-1 items-center gap-1"
                  onsubmit={(event) => {
                    event.preventDefault();
                    void commitRename();
                  }}
                >
                  <input
                    type="text"
                    bind:value={renameValue}
                    maxlength={80}
                    aria-label={t('shelf.renameCollection' as MessageKey, {
                      name: collection.name,
                    })}
                    aria-invalid={renameError}
                    class="min-w-0 flex-1 rounded-md border border-(--color-border) bg-(--color-surface) px-2 py-1"
                  />
                  <button
                    type="submit"
                    class="rounded-md bg-(--color-brand) px-2 py-1 font-medium text-white"
                    >{t('shelf.saveCollectionName' as MessageKey)}</button
                  >
                  <button
                    type="button"
                    class="rounded-md px-2 py-1 text-(--color-text-muted)"
                    onclick={() => (renamingId = null)}
                    >{t('shelf.cancelRename' as MessageKey)}</button
                  >
                </form>
                {#if renameError}
                  <span role="alert" class="text-(--color-danger)"
                    >{t('shelf.collectionNameInvalid' as MessageKey)}</span
                  >
                {/if}
              {:else}
                <span class="min-w-0 flex-1 truncate text-(--color-text-muted)"
                  >{collection.name}</span
                >
                <button
                  type="button"
                  class="rounded p-1 text-(--color-text-muted) hover:text-(--color-primary)"
                  aria-label={t('shelf.renameCollection' as MessageKey, { name: collection.name })}
                  onclick={() => startRename(collection.id, collection.name)}
                  ><Pencil size={14} strokeWidth={1.8} aria-hidden="true" /></button
                >
                <button
                  type="button"
                  class="rounded p-1 text-(--color-text-muted) hover:text-(--color-danger)"
                  aria-label={t('shelf.deleteCollection' as MessageKey, { name: collection.name })}
                  onclick={() => removeCollection(collection.id, collection.name)}
                  ><Trash2 size={14} strokeWidth={1.8} aria-hidden="true" /></button
                >
              {/if}
            </li>
          {/each}
        </ul>
      {/if}
      <form
        class="flex items-center gap-2"
        onsubmit={(event) => {
          event.preventDefault();
          void createAndAdd();
        }}
      >
        <input
          type="text"
          bind:value={newName}
          placeholder={t('shelf.newCollectionPlaceholder' as MessageKey)}
          aria-label={t('shelf.newCollectionPlaceholder' as MessageKey)}
          class="min-w-0 flex-1 rounded-md border border-(--color-border) bg-(--color-surface) px-2 py-1 text-xs"
        />
        <button
          type="submit"
          disabled={!newName.trim()}
          class="rounded-md bg-(--color-brand) px-2.5 py-1 text-xs font-medium text-white disabled:opacity-40"
          >{t('shelf.createCollection' as MessageKey)}</button
        >
      </form>
    </div>
  {/if}
</section>
