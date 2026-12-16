alter table public.user_books add column rating smallint null check (rating between 1 and 5), add column rating_updated_at timestamptz null;
