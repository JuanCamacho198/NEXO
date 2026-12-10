-- Ratings allow half stars (0.5 … 5 in 0.5 steps). Existing whole-star values keep their meaning.
alter table public.user_books drop constraint user_books_rating_check;
alter table public.user_books alter column rating type numeric(2,1) using rating::numeric(2,1);
alter table public.user_books add constraint user_books_rating_check
  check (rating >= 0.5 and rating <= 5 and rating * 2 = trunc(rating * 2));
