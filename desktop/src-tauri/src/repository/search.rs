use super::LibraryRepository;
use super::{DEFAULT_SEARCH_PAGE_SIZE, MAX_SEARCH_PAGE_SIZE};
use crate::error::{AppError, AppResult};
use crate::models::{
    IndexBookTextInput, SearchBookTextInput, SearchBookTextResponse, SearchResultDto,
};
use chrono::Utc;
use rusqlite::{params, OptionalExtension};
use uuid::Uuid;

pub fn index_book_text(repo: &mut LibraryRepository, payload: IndexBookTextInput) -> AppResult<()> {
    let book_id = payload.book_id.trim();
    if book_id.is_empty() {
        return Err(AppError::MissingBookId);
    }

    let tx = repo.connection.transaction()?;

    tx.execute("DELETE FROM book_text_fts WHERE book_id = ?1", params![book_id])?;
    tx.execute("DELETE FROM book_text_chunks WHERE book_id = ?1", params![book_id])?;

    let now = Utc::now().to_rfc3339();
    for chunk in payload.chunks {
        if chunk.locator.trim().is_empty() || chunk.text_content.trim().is_empty() {
            continue;
        }

        let chunk_id = Uuid::new_v4().to_string();
        tx.execute(
                "INSERT INTO book_text_chunks (id, book_id, locator, chunk_index, text_content, created_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
                params![
                    chunk_id,
                    book_id,
                    chunk.locator,
                    chunk.chunk_index,
                    chunk.text_content,
                    now,
                ],
            )?;

        tx.execute(
            "INSERT INTO book_text_fts (chunk_id, book_id, locator, text_content)
                 VALUES (?1, ?2, ?3, ?4)",
            params![chunk_id, book_id, chunk.locator, chunk.text_content],
        )?;
    }

    tx.commit()?;
    Ok(())
}

pub fn has_book_text_index(repo: &LibraryRepository, book_id: &str) -> AppResult<bool> {
    let found: Option<i64> = repo
        .connection
        .query_row(
            "SELECT 1 FROM book_text_chunks WHERE book_id = ?1 LIMIT 1",
            params![book_id.trim()],
            |row| row.get(0),
        )
        .optional()?;
    Ok(found.is_some())
}

pub fn search_book_text(
    repo: &LibraryRepository,
    payload: SearchBookTextInput,
) -> AppResult<SearchBookTextResponse> {
    let book_id = payload.book_id.trim();
    if book_id.is_empty() {
        return Err(AppError::MissingBookId);
    }

    let query = LibraryRepository::build_fts_match_query(&payload.query)?;
    let page = payload.page.max(1);
    let page_size = if payload.page_size <= 0 {
        DEFAULT_SEARCH_PAGE_SIZE
    } else {
        payload.page_size.min(MAX_SEARCH_PAGE_SIZE)
    };

    let total: i64 = repo.connection.query_row(
        "SELECT COUNT(*)
             FROM book_text_fts
             WHERE book_id = ?1
               AND book_text_fts MATCH ?2",
        params![book_id, &query],
        |row| row.get(0),
    )?;

    let offset = (page - 1) * page_size;
    if offset >= total {
        return Ok(SearchBookTextResponse { items: Vec::new(), total, page, page_size });
    }

    let mut statement = repo.connection.prepare(
        "SELECT fts.chunk_id,
                    fts.book_id,
                    fts.locator,
                    snippet(book_text_fts, 3, '[', ']', '...', 18) AS snippet,
                    bm25(book_text_fts) AS rank
             FROM book_text_fts fts
             JOIN book_text_chunks chunks
               ON chunks.id = fts.chunk_id
             WHERE fts.book_id = ?1
               AND book_text_fts MATCH ?2
             ORDER BY rank ASC, chunks.chunk_index ASC, fts.chunk_id ASC
             LIMIT ?3 OFFSET ?4",
    )?;

    let rows = statement.query_map(params![book_id, &query, page_size, offset], |row| {
        Ok(SearchResultDto {
            chunk_id: row.get(0)?,
            book_id: row.get(1)?,
            locator: row.get(2)?,
            snippet: row.get(3)?,
            rank: row.get(4)?,
        })
    })?;

    let items = rows.collect::<Result<Vec<_>, _>>()?;
    Ok(SearchBookTextResponse { items, total, page, page_size })
}
pub(super) fn build_fts_match_query(query: &str) -> AppResult<String> {
    let tokens: Vec<String> = query
        .split_whitespace()
        .map(|token| token.trim())
        .filter(|token| !token.is_empty())
        .map(|token| token.replace('"', "\"\""))
        .map(|token| format!("\"{}\"", token))
        .collect();

    if tokens.is_empty() {
        return Err(AppError::InvalidInput("Search query cannot be empty".to_string()));
    }

    Ok(tokens.join(" AND "))
}
#[cfg(test)]
mod tests {
    use super::*;
    use crate::repository::tests::{insert_book, new_repository};

    #[test]
    fn search_sanitization_quotes_tokens_for_fts_match() {
        let query = LibraryRepository::build_fts_match_query("alpha \"beta\" gamma").unwrap();
        assert!(query.contains("\"alpha\""));
        assert!(query.contains("\"\"\"beta\"\"\""));
        assert!(query.contains("\"gamma\""));
        assert!(query.contains("AND"));
    }

    #[test]
    fn a_book_reports_an_index_only_after_its_text_is_indexed() {
        let mut repository = new_repository();
        insert_book(&repository, "book-indexed", "C:/library/book-indexed.pdf");
        assert!(!repository.has_book_text_index("book-indexed").unwrap());

        repository
            .index_book_text(IndexBookTextInput {
                book_id: "book-indexed".to_string(),
                chunks: vec![crate::models::IndexBookTextChunkInput {
                    locator: "page:3".to_string(),
                    chunk_index: 3,
                    text_content: "sleep pressure builds".to_string(),
                }],
            })
            .unwrap();

        assert!(repository.has_book_text_index("book-indexed").unwrap());
        assert!(!repository.has_book_text_index("another-book").unwrap());
    }

    #[test]
    fn search_result_page_size_is_bounded_to_200() {
        let mut repository = new_repository();
        insert_book(&repository, "book-search", "C:/library/book-search.epub");

        let chunks = (0..250)
            .map(|index| crate::models::IndexBookTextChunkInput {
                locator: format!("cfi-{index}"),
                chunk_index: index,
                text_content: format!("keyword repeated text {index}"),
            })
            .collect::<Vec<_>>();

        repository
            .index_book_text(IndexBookTextInput { book_id: "book-search".to_string(), chunks })
            .unwrap();

        let response = repository
            .search_book_text(SearchBookTextInput {
                book_id: "book-search".to_string(),
                query: "keyword".to_string(),
                page: 1,
                page_size: 500,
            })
            .unwrap();

        assert_eq!(response.page_size, 200);
        assert_eq!(response.items.len(), 200);
        assert_eq!(response.total, 250);
    }

    #[test]
    fn search_returns_empty_when_paging_beyond_final_results() {
        let mut repository = new_repository();
        insert_book(&repository, "book-pagination", "C:/library/book-pagination.epub");

        let chunks = (0..450)
            .map(|index| crate::models::IndexBookTextChunkInput {
                locator: format!("loc-{index}"),
                chunk_index: index,
                text_content: format!("needle phrase segment {index}"),
            })
            .collect::<Vec<_>>();

        repository
            .index_book_text(IndexBookTextInput { book_id: "book-pagination".to_string(), chunks })
            .unwrap();

        let final_page = repository
            .search_book_text(SearchBookTextInput {
                book_id: "book-pagination".to_string(),
                query: "needle".to_string(),
                page: 3,
                page_size: 200,
            })
            .unwrap();
        assert_eq!(final_page.items.len(), 50);
        assert_eq!(final_page.total, 450);

        let out_of_range = repository
            .search_book_text(SearchBookTextInput {
                book_id: "book-pagination".to_string(),
                query: "needle".to_string(),
                page: 4,
                page_size: 200,
            })
            .unwrap();
        assert!(out_of_range.items.is_empty());
        assert_eq!(out_of_range.total, 450);
    }
}
