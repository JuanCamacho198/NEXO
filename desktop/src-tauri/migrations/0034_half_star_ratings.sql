-- 0034_half_star_ratings: books.rating becomes REAL so it can hold 0.5 steps (0.5-5).
-- Existing whole-star values carry over unchanged.
ALTER TABLE books ADD COLUMN rating_half REAL CHECK (
  rating_half IS NULL OR (rating_half BETWEEN 0.5 AND 5 AND rating_half * 2 = CAST(rating_half * 2 AS INTEGER))
);
UPDATE books SET rating_half = rating;
ALTER TABLE books DROP COLUMN rating;
ALTER TABLE books RENAME COLUMN rating_half TO rating;
