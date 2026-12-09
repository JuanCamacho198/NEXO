-- Production backup taken 2026-12-08 BEFORE fix/db-hardening changes.
-- Restore: drop the changed policies/indexes and run the relevant lines below.
-- POLICIES (public + storage)
create policy "Users own bookmarks" on public.bookmarks as PERMISSIVE for ALL to authenticated using ((auth.uid() = user_id)) with check ((auth.uid() = user_id));
create policy devices_delete_own on public.devices as PERMISSIVE for DELETE to authenticated using ((auth.uid() = user_id));
create policy devices_insert_own on public.devices as PERMISSIVE for INSERT to authenticated with check ((auth.uid() = user_id));
create policy devices_select_own on public.devices as PERMISSIVE for SELECT to authenticated using ((auth.uid() = user_id));
create policy devices_update_own on public.devices as PERMISSIVE for UPDATE to authenticated using ((auth.uid() = user_id));
create policy "Users own highlight_tags" on public.highlight_tags as PERMISSIVE for ALL to authenticated using ((EXISTS ( SELECT 1
   FROM highlights
  WHERE ((highlights.id = highlight_tags.highlight_id) AND (highlights.user_id = auth.uid())))));
create policy "Users own highlights" on public.highlights as PERMISSIVE for ALL to authenticated using ((auth.uid() = user_id)) with check ((auth.uid() = user_id));
create policy book_covers_insert_own on storage.objects as PERMISSIVE for INSERT to authenticated with check (((bucket_id = 'book-covers'::text) AND ((storage.foldername(name))[2] = ( SELECT (auth.uid())::text AS uid))));
create policy book_covers_select_own on storage.objects as PERMISSIVE for SELECT to authenticated using (((bucket_id = 'book-covers'::text) AND ((owner_id = ( SELECT (auth.uid())::text AS uid)) OR ((storage.foldername(name))[2] = ( SELECT (auth.uid())::text AS uid)))));
create policy book_covers_update_own on storage.objects as PERMISSIVE for UPDATE to authenticated using (((bucket_id = 'book-covers'::text) AND ((owner_id = ( SELECT (auth.uid())::text AS uid)) OR ((storage.foldername(name))[2] = ( SELECT (auth.uid())::text AS uid))))) with check (((bucket_id = 'book-covers'::text) AND ((storage.foldername(name))[2] = ( SELECT (auth.uid())::text AS uid))));
create policy "Users can insert own reading progress" on public.reading_progress as PERMISSIVE for INSERT to authenticated with check ((auth.uid() = user_id));
create policy "Users can update own reading progress" on public.reading_progress as PERMISSIVE for UPDATE to authenticated using ((auth.uid() = user_id));
create policy "Users can view own reading progress" on public.reading_progress as PERMISSIVE for SELECT to authenticated using ((auth.uid() = user_id));
create policy reading_sessions_delete on public.reading_sessions as PERMISSIVE for DELETE to authenticated using ((( SELECT auth.uid() AS uid) = user_id));
create policy reading_sessions_insert on public.reading_sessions as PERMISSIVE for INSERT to authenticated with check ((( SELECT auth.uid() AS uid) = user_id));
create policy reading_sessions_select on public.reading_sessions as PERMISSIVE for SELECT to authenticated using ((( SELECT auth.uid() AS uid) = user_id));
create policy reading_sessions_update on public.reading_sessions as PERMISSIVE for UPDATE to authenticated using ((( SELECT auth.uid() AS uid) = user_id)) with check ((( SELECT auth.uid() AS uid) = user_id));
create policy "Users own tags" on public.tags as PERMISSIVE for ALL to authenticated using ((auth.uid() = user_id)) with check ((auth.uid() = user_id));
create policy user_books_delete_own on public.user_books as PERMISSIVE for DELETE to authenticated using ((( SELECT auth.uid() AS uid) = user_id));
create policy user_books_insert_own on public.user_books as PERMISSIVE for INSERT to authenticated with check ((( SELECT auth.uid() AS uid) = user_id));
create policy user_books_select_own on public.user_books as PERMISSIVE for SELECT to authenticated using ((( SELECT auth.uid() AS uid) = user_id));
create policy user_books_update_own on public.user_books as PERMISSIVE for UPDATE to authenticated using ((( SELECT auth.uid() AS uid) = user_id)) with check ((( SELECT auth.uid() AS uid) = user_id));
create policy udw_delete on public.user_dictionary_words as PERMISSIVE for DELETE to authenticated using ((( SELECT auth.uid() AS uid) = user_id));
create policy udw_insert on public.user_dictionary_words as PERMISSIVE for INSERT to authenticated with check ((( SELECT auth.uid() AS uid) = user_id));
create policy udw_select on public.user_dictionary_words as PERMISSIVE for SELECT to authenticated using ((( SELECT auth.uid() AS uid) = user_id));
create policy udw_update on public.user_dictionary_words as PERMISSIVE for UPDATE to authenticated using ((( SELECT auth.uid() AS uid) = user_id)) with check ((( SELECT auth.uid() AS uid) = user_id));
create policy user_preferences_delete on public.user_preferences as PERMISSIVE for DELETE to authenticated using ((( SELECT auth.uid() AS uid) = user_id));
create policy user_preferences_insert on public.user_preferences as PERMISSIVE for INSERT to authenticated with check ((( SELECT auth.uid() AS uid) = user_id));
create policy user_preferences_select on public.user_preferences as PERMISSIVE for SELECT to authenticated using ((( SELECT auth.uid() AS uid) = user_id));
create policy user_preferences_update on public.user_preferences as PERMISSIVE for UPDATE to authenticated using ((( SELECT auth.uid() AS uid) = user_id)) with check ((( SELECT auth.uid() AS uid) = user_id));

-- TABLE GRANTS (anon and authenticated had the identical full set on all 10 public tables)
grant DELETE, INSERT, REFERENCES, SELECT, TRIGGER, TRUNCATE, UPDATE on public.bookmarks, public.devices, public.highlight_tags, public.highlights, public.reading_progress, public.reading_sessions, public.tags, public.user_books, public.user_dictionary_words, public.user_preferences to anon;
grant DELETE, INSERT, REFERENCES, SELECT, TRIGGER, TRUNCATE, UPDATE on public.bookmarks, public.devices, public.highlight_tags, public.highlights, public.reading_progress, public.reading_sessions, public.tags, public.user_books, public.user_dictionary_words, public.user_preferences to authenticated;

-- INDEXES (public)
CREATE UNIQUE INDEX bookmarks_pkey ON public.bookmarks USING btree (id);
CREATE UNIQUE INDEX idx_bm_active ON public.bookmarks USING btree (user_id, book_id, COALESCE(cfi_location, ''::text)) WHERE (deleted_at IS NULL);
CREATE INDEX idx_bm_updated ON public.bookmarks USING btree (updated_at DESC);
CREATE INDEX idx_bm_user_book ON public.bookmarks USING btree (user_id, book_id);
CREATE UNIQUE INDEX devices_pkey ON public.devices USING btree (id);
CREATE UNIQUE INDEX idx_devices_user_hardware ON public.devices USING btree (user_id, hardware_id);
CREATE UNIQUE INDEX highlight_tags_pkey ON public.highlight_tags USING btree (highlight_id, tag_id);
CREATE INDEX idx_ht_tag ON public.highlight_tags USING btree (tag_id);
CREATE UNIQUE INDEX highlights_pkey ON public.highlights USING btree (id);
CREATE INDEX idx_hl_updated ON public.highlights USING btree (updated_at DESC);
CREATE INDEX idx_hl_user_book ON public.highlights USING btree (user_id, book_id);
CREATE INDEX idx_reading_progress_updated ON public.reading_progress USING btree (updated_at DESC);
CREATE INDEX idx_reading_progress_user_book ON public.reading_progress USING btree (user_id, book_id);
CREATE UNIQUE INDEX reading_progress_pkey ON public.reading_progress USING btree (id);
CREATE UNIQUE INDEX reading_progress_user_id_book_id_key ON public.reading_progress USING btree (user_id, book_id);
CREATE UNIQUE INDEX reading_sessions_pkey ON public.reading_sessions USING btree (id);
CREATE INDEX reading_sessions_user_date_idx ON public.reading_sessions USING btree (user_id, date);
CREATE UNIQUE INDEX tags_pkey ON public.tags USING btree (id);
CREATE UNIQUE INDEX tags_user_id_name_key ON public.tags USING btree (user_id, name);
CREATE INDEX idx_user_books_lifecycle_version ON public.user_books USING btree (user_id, lifecycle, catalog_version DESC);
CREATE INDEX idx_user_books_remote_reference ON public.user_books USING btree (user_id, remote_provider, remote_file_id) WHERE (remote_file_id IS NOT NULL);
CREATE INDEX idx_user_books_updated ON public.user_books USING btree (updated_at DESC);
CREATE UNIQUE INDEX idx_user_books_user_content_hash ON public.user_books USING btree (user_id, content_hash) WHERE ((content_hash IS NOT NULL) AND (recovery_protocol = 'recovery_protocol_v1'::text));
CREATE UNIQUE INDEX user_books_pkey ON public.user_books USING btree (user_id, id);
CREATE INDEX idx_udw_norm ON public.user_dictionary_words USING btree (normalized_word);
CREATE INDEX idx_udw_updated ON public.user_dictionary_words USING btree (updated_at);
CREATE INDEX idx_udw_user ON public.user_dictionary_words USING btree (user_id);
CREATE UNIQUE INDEX user_dictionary_words_pkey ON public.user_dictionary_words USING btree (id);
CREATE UNIQUE INDEX user_dictionary_words_user_id_normalized_word_key ON public.user_dictionary_words USING btree (user_id, normalized_word);
CREATE UNIQUE INDEX user_preferences_pkey ON public.user_preferences USING btree (user_id);

-- FUNCTION ACLs (public schema)
-- lww_skip_stale_or_undelete(): postgres=X/postgres service_role=X/postgres
-- lww_skip_stale_update(): postgres=X/postgres service_role=X/postgres
-- mark_tour_completed(text): postgres=X/postgres authenticated=X/postgres service_role=X/postgres
-- reset_completed_tours(): postgres=X/postgres authenticated=X/postgres service_role=X/postgres
-- rls_auto_enable(): postgres=X/postgres service_role=X/postgres
-- reading_progress had NO foreign key; public.prune_soft_deleted did not exist.
-- highlights before: total 5648 kB, indexes 5448 kB, 190 rows.

-- Unschedule daily prune (20261209133901_schedule_prune_soft_deleted):
-- select cron.unschedule('prune-soft-deleted');

-- user_books_rating (20261209232941) reverse:
-- alter table public.user_books drop column rating, drop column rating_updated_at;

-- book_status_favorite_collections (20261209234139) reverse:
-- drop table public.collection_books;
-- drop table public.collections;
-- alter table public.user_books drop column reading_status, drop column reading_status_updated_at, drop column is_favorite, drop column favorite_updated_at;
-- Then restore prune_soft_deleted from 20261208223153_storage_layout_retention.sql (drop the two collection deletes).
