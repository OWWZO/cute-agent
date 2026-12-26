-- Keep the source's publication-time text so date-only listings retain their precision.
ALTER TABLE hotspot_article MODIFY COLUMN publication_time VARCHAR(40) NULL;

UPDATE hotspot_article
SET publication_time = CONCAT(
        REPLACE(SUBSTRING_INDEX(publication_time, '.', 1), ' ', 'T'),
        '.000Z')
WHERE publication_time IS NOT NULL
  AND publication_time NOT LIKE '%T%';
