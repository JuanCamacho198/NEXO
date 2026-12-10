use super::book_user_state::{
    is_newer, normalize_stamp, now_stamp, resolve_stamp, FAVORITES_COLLECTION_ID,
};
use super::LibraryRepository;
use crate::error::{AppError, AppResult};
use crate::models::CollectionDto;
use rusqlite::{params, OptionalExtension};
use serde::{Deserialize, Serialize};

const COLLECTION_COLUMNS: &str = "id, name, color, is_system, created_at, remote_id, updated_at";

fn map_collection(row: &rusqlite::Row<'_>) -> rusqlite::Result<CollectionDto> {
    Ok(CollectionDto {
        id: row.get(0)?,
        name: row.get(1)?,
        color: row.get(2)?,
        is_system: row.get::<_, i32>(3)? != 0,
        created_at: row.get(4)?,
        remote_id: row.get(5)?,
        updated_at: row.get(6)?,
    })
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct RemoteCollection {
    pub remote_id: String,
    pub name: String,
    pub color: Option<String>,
    pub created_at: Option<String>,
    pub updated_at: String,
    pub deleted_at: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct RemoteCollectionBook {
    pub collection_remote_id: String,
    pub book_id: String,
    pub updated_at: String,
    pub deleted_at: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct CollectionMembershipDto {
    pub collection_remote_id: String,
    pub book_id: String,
    pub updated_at: String,
}

pub fn create_collection(
    repo: &LibraryRepository,
    name: &str,
    color: Option<&str>,
) -> AppResult<CollectionDto> {
    let name = name.trim();
    if name.is_empty() {
        return Err(AppError::InvalidInput("Collection name is required".to_string()));
    }

    let now = now_stamp();
    let remote_id = uuid::Uuid::new_v4().to_string();
    repo.connection.execute(
        "INSERT INTO collections (name, color, is_system, created_at, remote_id, updated_at)
         VALUES (?1, ?2, 0, ?3, ?4, ?3)",
        params![name, color, now, remote_id],
    )?;

    let id = repo.connection.last_insert_rowid();
    Ok(CollectionDto {
        id,
        name: name.to_string(),
        color: color.map(String::from),
        is_system: false,
        created_at: now.clone(),
        remote_id: Some(remote_id),
        updated_at: Some(now),
    })
}

pub fn update_collection(
    repo: &LibraryRepository,
    id: i64,
    name: &str,
    color: Option<&str>,
    updated_at: Option<&str>,
) -> AppResult<CollectionDto> {
    let name = name.trim();
    if name.is_empty() {
        return Err(AppError::InvalidInput("Collection name is required".to_string()));
    }
    let stamp = resolve_stamp(updated_at)?;
    let changed = repo.connection.execute(
        "UPDATE collections SET name = ?1, color = ?2, updated_at = ?3
         WHERE id = ?4 AND is_system = 0 AND deleted_at IS NULL",
        params![name, color, stamp, id],
    )?;
    if changed == 0 {
        return Err(AppError::NotFound("Collection not found".to_string()));
    }
    Ok(repo.connection.query_row(
        &format!("SELECT {COLLECTION_COLUMNS} FROM collections WHERE id = ?1"),
        params![id],
        map_collection,
    )?)
}

pub fn delete_collection(
    repo: &LibraryRepository,
    id: i64,
    updated_at: Option<&str>,
) -> AppResult<()> {
    if id <= 0 {
        return Err(AppError::InvalidInput("Invalid collection id".to_string()));
    }

    let is_system: Option<i32> = repo
        .connection
        .query_row(
            "SELECT is_system FROM collections WHERE id = ?1 AND deleted_at IS NULL",
            params![id],
            |row| row.get(0),
        )
        .optional()?;
    // One lookup, one classification: a missing row is `NotFound` (it was
    // reported as `InvalidInput` / `VALIDATION_ERROR`, which told the caller
    // their input was wrong when the row simply was not there).
    let is_system = match is_system {
        None => return Err(AppError::NotFound("Collection not found".to_string())),
        Some(flag) => flag,
    };
    if is_system == 1 {
        return Err(AppError::InvalidInput("Cannot delete system collection".to_string()));
    }

    let stamp = resolve_stamp(updated_at)?;
    let tx = repo.connection.unchecked_transaction()?;
    tx.execute(
        "UPDATE book_collections SET deleted_at = ?2, updated_at = ?2
         WHERE collection_id = ?1 AND deleted_at IS NULL",
        params![id, stamp],
    )?;
    tx.execute(
        "UPDATE collections SET deleted_at = ?2, updated_at = ?2 WHERE id = ?1",
        params![id, stamp],
    )?;
    tx.commit()?;
    Ok(())
}

pub fn list_collections(repo: &LibraryRepository) -> AppResult<Vec<CollectionDto>> {
    let mut statement = repo.connection.prepare(&format!(
        "SELECT {COLLECTION_COLUMNS} FROM collections WHERE deleted_at IS NULL
         ORDER BY is_system DESC, name ASC"
    ))?;
    let rows = statement.query_map([], map_collection)?;
    Ok(rows.collect::<Result<Vec<_>, _>>()?)
}

pub fn add_book_to_collection(
    repo: &LibraryRepository,
    book_id: &str,
    collection_id: i64,
    updated_at: Option<&str>,
) -> AppResult<()> {
    let book_id = book_id.trim();
    if book_id.is_empty() {
        return Err(AppError::MissingBookId);
    }
    if collection_id <= 0 {
        return Err(AppError::InvalidInput("Invalid collection id".to_string()));
    }

    let collection_exists: Option<i32> = repo
        .connection
        .query_row(
            "SELECT 1 FROM collections WHERE id = ?1 AND deleted_at IS NULL",
            params![collection_id],
            |row| row.get(0),
        )
        .optional()?;
    if collection_exists.is_none() {
        return Err(AppError::InvalidInput("Collection not found".to_string()));
    }

    let book_exists: Option<String> = repo
        .connection
        .query_row(
            "SELECT id FROM books WHERE id = ?1 AND deleted_at IS NULL",
            params![book_id],
            |row| row.get(0),
        )
        .optional()?;
    if book_exists.is_none() {
        return Err(AppError::InvalidInput("Book not found".to_string()));
    }

    let stamp = resolve_stamp(updated_at)?;
    let tx = repo.connection.unchecked_transaction()?;
    tx.execute(
        "INSERT INTO book_collections (book_id, collection_id, updated_at) VALUES (?1, ?2, ?3)
         ON CONFLICT(book_id, collection_id) DO UPDATE SET
           deleted_at = NULL, updated_at = excluded.updated_at",
        params![book_id, collection_id, stamp],
    )?;
    stamp_favorite_if_needed(&tx, book_id, collection_id, &stamp)?;
    tx.commit()?;
    Ok(())
}

pub fn remove_book_from_collection(
    repo: &LibraryRepository,
    book_id: &str,
    collection_id: i64,
    updated_at: Option<&str>,
) -> AppResult<()> {
    let book_id = book_id.trim();
    if book_id.is_empty() {
        return Err(AppError::MissingBookId);
    }
    if collection_id <= 0 {
        return Err(AppError::InvalidInput("Invalid collection id".to_string()));
    }

    let stamp = resolve_stamp(updated_at)?;
    let tx = repo.connection.unchecked_transaction()?;
    tx.execute(
        "UPDATE book_collections SET deleted_at = ?3, updated_at = ?3
         WHERE book_id = ?1 AND collection_id = ?2 AND deleted_at IS NULL",
        params![book_id, collection_id, stamp],
    )?;
    stamp_favorite_if_needed(&tx, book_id, collection_id, &stamp)?;
    tx.commit()?;
    Ok(())
}

fn stamp_favorite_if_needed(
    tx: &rusqlite::Transaction<'_>,
    book_id: &str,
    collection_id: i64,
    stamp: &str,
) -> AppResult<()> {
    if collection_id == FAVORITES_COLLECTION_ID {
        tx.execute(
            "UPDATE books SET favorite_updated_at = ?1 WHERE id = ?2",
            params![stamp, book_id],
        )?;
    }
    Ok(())
}

pub fn get_book_collections(
    repo: &LibraryRepository,
    book_id: &str,
) -> AppResult<Vec<CollectionDto>> {
    let book_id = book_id.trim();
    if book_id.is_empty() {
        return Err(AppError::MissingBookId);
    }

    let mut statement = repo.connection.prepare(
        "SELECT c.id, c.name, c.color, c.is_system, c.created_at, c.remote_id, c.updated_at
             FROM collections c
             JOIN book_collections bc ON bc.collection_id = c.id
             WHERE bc.book_id = ?1 AND bc.deleted_at IS NULL AND c.deleted_at IS NULL
             ORDER BY c.is_system DESC, c.name ASC",
    )?;
    let rows = statement.query_map(params![book_id], map_collection)?;
    Ok(rows.collect::<Result<Vec<_>, _>>()?)
}

/// Live memberships of user collections, for the first sync to push.
pub fn list_collection_memberships(
    repo: &LibraryRepository,
) -> AppResult<Vec<CollectionMembershipDto>> {
    let mut statement = repo.connection.prepare(
        "SELECT c.remote_id, bc.book_id, COALESCE(bc.updated_at, c.updated_at)
         FROM book_collections bc
         JOIN collections c ON c.id = bc.collection_id
         JOIN books b ON b.id = bc.book_id AND b.deleted_at IS NULL
         WHERE c.is_system = 0 AND c.remote_id IS NOT NULL
           AND c.deleted_at IS NULL AND bc.deleted_at IS NULL",
    )?;
    let rows = statement.query_map([], |row| {
        Ok(CollectionMembershipDto {
            collection_remote_id: row.get(0)?,
            book_id: row.get(1)?,
            updated_at: row.get(2)?,
        })
    })?;
    Ok(rows.collect::<Result<Vec<_>, _>>()?)
}

/// Applies pulled collections then memberships in one transaction. A remote delete removes the
/// collection locally (the server already holds the tombstone); everything else is per-row
/// last-write-wins on `updated_at`. Memberships of books not on this device are skipped.
pub fn apply_remote_collections(
    repo: &LibraryRepository,
    collections: &[RemoteCollection],
    memberships: &[RemoteCollectionBook],
) -> AppResult<()> {
    let tx = repo.connection.unchecked_transaction()?;

    for remote in collections {
        let local: Option<(i64, Option<String>)> = tx
            .query_row(
                "SELECT id, updated_at FROM collections WHERE remote_id = ?1",
                params![remote.remote_id],
                |row| Ok((row.get(0)?, row.get(1)?)),
            )
            .optional()?;
        let stamp = normalize_stamp(&remote.updated_at);
        match (local, remote.deleted_at.is_some()) {
            (None, true) => {}
            (None, false) => {
                let name = remote.name.trim();
                if name.is_empty() || stamp.is_none() {
                    continue;
                }
                let created = remote
                    .created_at
                    .as_deref()
                    .and_then(normalize_stamp)
                    .unwrap_or_else(now_stamp);
                tx.execute(
                    "INSERT INTO collections
                       (name, color, is_system, created_at, remote_id, updated_at)
                     VALUES (?1, ?2, 0, ?3, ?4, ?5)",
                    params![name, remote.color, created, remote.remote_id, stamp],
                )?;
            }
            (Some((id, _)), true) => {
                tx.execute("DELETE FROM book_collections WHERE collection_id = ?1", params![id])?;
                tx.execute("DELETE FROM collections WHERE id = ?1", params![id])?;
            }
            (Some((id, local_stamp)), false) => {
                let name = remote.name.trim();
                if !name.is_empty() && is_newer(&remote.updated_at, local_stamp.as_deref()) {
                    tx.execute(
                        "UPDATE collections
                         SET name = ?1, color = ?2, updated_at = ?3, deleted_at = NULL
                         WHERE id = ?4",
                        params![name, remote.color, stamp, id],
                    )?;
                }
            }
        }
    }

    for remote in memberships {
        let collection_id: Option<i64> = tx
            .query_row(
                "SELECT id FROM collections WHERE remote_id = ?1 AND deleted_at IS NULL",
                params![remote.collection_remote_id],
                |row| row.get(0),
            )
            .optional()?;
        let Some(collection_id) = collection_id else {
            continue;
        };
        let book_exists: Option<i32> = tx
            .query_row(
                "SELECT 1 FROM books WHERE id = ?1 AND deleted_at IS NULL",
                params![remote.book_id],
                |row| row.get(0),
            )
            .optional()?;
        if book_exists.is_none() {
            continue;
        }
        let local: Option<Option<String>> = tx
            .query_row(
                "SELECT updated_at FROM book_collections WHERE book_id = ?1 AND collection_id = ?2",
                params![remote.book_id, collection_id],
                |row| row.get(0),
            )
            .optional()?;
        let local_stamp = local.as_ref().and_then(|stamp| stamp.as_deref());
        if !is_newer(&remote.updated_at, local_stamp) {
            continue;
        }
        let stamp = normalize_stamp(&remote.updated_at);
        if remote.deleted_at.is_some() {
            if local.is_some() {
                tx.execute(
                    "UPDATE book_collections SET deleted_at = ?3, updated_at = ?3
                     WHERE book_id = ?1 AND collection_id = ?2",
                    params![remote.book_id, collection_id, stamp],
                )?;
            }
        } else {
            tx.execute(
                "INSERT INTO book_collections (book_id, collection_id, updated_at)
                 VALUES (?1, ?2, ?3)
                 ON CONFLICT(book_id, collection_id) DO UPDATE SET
                   deleted_at = NULL, updated_at = excluded.updated_at",
                params![remote.book_id, collection_id, stamp],
            )?;
        }
    }

    tx.commit()?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::repository::tests::{insert_book, new_repository};

    fn remote_collection(remote_id: &str, name: &str, updated: &str) -> RemoteCollection {
        RemoteCollection {
            remote_id: remote_id.to_string(),
            name: name.to_string(),
            color: None,
            created_at: None,
            updated_at: updated.to_string(),
            deleted_at: None,
        }
    }

    fn membership(
        remote_id: &str,
        book: &str,
        updated: &str,
        deleted: bool,
    ) -> RemoteCollectionBook {
        RemoteCollectionBook {
            collection_remote_id: remote_id.to_string(),
            book_id: book.to_string(),
            updated_at: updated.to_string(),
            deleted_at: deleted.then(|| updated.to_string()),
        }
    }

    #[test]
    fn create_assigns_a_remote_uuid_and_rename_stamps() {
        let repo = new_repository();
        let created = create_collection(&repo, "Sci-fi", None).unwrap();
        let remote_id = created.remote_id.clone().expect("remote id");
        assert!(uuid::Uuid::parse_str(&remote_id).is_ok());

        let renamed =
            update_collection(&repo, created.id, "Ciencia ficción", Some("#fff"), None).unwrap();
        assert_eq!(renamed.name, "Ciencia ficción");
        assert_eq!(renamed.remote_id.as_deref(), Some(remote_id.as_str()));
    }

    #[test]
    fn delete_is_soft_and_hides_the_collection_and_its_memberships() {
        let repo = new_repository();
        insert_book(&repo, "b1", "/b1.epub");
        let created = create_collection(&repo, "Lista", None).unwrap();
        add_book_to_collection(&repo, "b1", created.id, None).unwrap();
        assert_eq!(get_book_collections(&repo, "b1").unwrap().len(), 1);

        delete_collection(&repo, created.id, None).unwrap();
        assert!(list_collections(&repo).unwrap().iter().all(|c| c.id != created.id));
        assert!(get_book_collections(&repo, "b1").unwrap().is_empty());
        let deleted: Option<String> = repo
            .connection
            .query_row(
                "SELECT deleted_at FROM collections WHERE id = ?1",
                params![created.id],
                |r| r.get(0),
            )
            .unwrap();
        assert!(deleted.is_some());
    }

    #[test]
    fn removing_and_readding_a_book_revives_the_same_row() {
        let repo = new_repository();
        insert_book(&repo, "b1", "/b1.epub");
        let created = create_collection(&repo, "Lista", None).unwrap();
        add_book_to_collection(&repo, "b1", created.id, Some("2026-12-01T00:00:00Z")).unwrap();
        remove_book_from_collection(&repo, "b1", created.id, Some("2026-12-02T00:00:00Z")).unwrap();
        assert!(get_book_collections(&repo, "b1").unwrap().is_empty());
        add_book_to_collection(&repo, "b1", created.id, Some("2026-12-03T00:00:00Z")).unwrap();
        assert_eq!(get_book_collections(&repo, "b1").unwrap().len(), 1);
    }

    #[test]
    fn system_collection_cannot_be_deleted_or_renamed() {
        let repo = new_repository();
        assert!(delete_collection(&repo, FAVORITES_COLLECTION_ID, None).is_err());
        assert!(update_collection(&repo, FAVORITES_COLLECTION_ID, "x", None, None).is_err());
    }

    #[test]
    fn pull_maps_remote_uuid_to_one_local_id_and_is_idempotent() {
        let repo = new_repository();
        insert_book(&repo, "b1", "/b1.epub");
        let uuid = "11111111-1111-4111-8111-111111111111";
        let remote = [remote_collection(uuid, "Remota", "2026-12-01T00:00:00Z")];
        let members = [membership(uuid, "b1", "2026-12-01T00:00:00Z", false)];
        apply_remote_collections(&repo, &remote, &members).unwrap();
        apply_remote_collections(&repo, &remote, &members).unwrap();

        let all: Vec<_> =
            list_collections(&repo).unwrap().into_iter().filter(|c| !c.is_system).collect();
        assert_eq!(all.len(), 1);
        assert_eq!(all[0].remote_id.as_deref(), Some(uuid));
        let of_book = get_book_collections(&repo, "b1").unwrap();
        assert_eq!(of_book.len(), 1);
        assert_eq!(of_book[0].id, all[0].id);
    }

    #[test]
    fn pull_keeps_newer_local_rename_and_applies_newer_remote_rename() {
        let repo = new_repository();
        let created = create_collection(&repo, "Local", None).unwrap();
        let uuid = created.remote_id.clone().unwrap();
        update_collection(&repo, created.id, "Local v2", None, Some("2026-12-05T00:00:00Z"))
            .unwrap();

        let older = remote_collection(&uuid, "Remoto viejo", "2026-12-04T00:00:00+00:00");
        apply_remote_collections(&repo, &[older], &[]).unwrap();
        assert_eq!(
            list_collections(&repo).unwrap().iter().find(|c| c.id == created.id).unwrap().name,
            "Local v2"
        );

        let newer = remote_collection(&uuid, "Remoto nuevo", "2026-12-06T00:00:00+00:00");
        apply_remote_collections(&repo, &[newer], &[]).unwrap();
        assert_eq!(
            list_collections(&repo).unwrap().iter().find(|c| c.id == created.id).unwrap().name,
            "Remoto nuevo"
        );
    }

    #[test]
    fn pull_soft_delete_removes_the_collection_locally() {
        let repo = new_repository();
        insert_book(&repo, "b1", "/b1.epub");
        let created = create_collection(&repo, "Lista", None).unwrap();
        let uuid = created.remote_id.clone().unwrap();
        add_book_to_collection(&repo, "b1", created.id, None).unwrap();

        let mut gone = remote_collection(&uuid, "Lista", "2026-12-30T00:00:00Z");
        gone.deleted_at = Some("2026-12-30T00:00:00Z".to_string());
        apply_remote_collections(&repo, &[gone], &[]).unwrap();

        assert!(list_collections(&repo).unwrap().iter().all(|c| c.id != created.id));
        assert!(get_book_collections(&repo, "b1").unwrap().is_empty());
    }

    #[test]
    fn pull_membership_soft_delete_respects_last_write_wins() {
        let repo = new_repository();
        insert_book(&repo, "b1", "/b1.epub");
        let created = create_collection(&repo, "Lista", None).unwrap();
        let uuid = created.remote_id.clone().unwrap();
        add_book_to_collection(&repo, "b1", created.id, Some("2026-12-05T00:00:00Z")).unwrap();

        let stale = membership(&uuid, "b1", "2026-12-04T00:00:00Z", true);
        apply_remote_collections(&repo, &[], &[stale]).unwrap();
        assert_eq!(get_book_collections(&repo, "b1").unwrap().len(), 1);

        let fresh = membership(&uuid, "b1", "2026-12-06T00:00:00Z", true);
        apply_remote_collections(&repo, &[], &[fresh]).unwrap();
        assert!(get_book_collections(&repo, "b1").unwrap().is_empty());
    }

    #[test]
    fn favorite_membership_stamps_the_favorite_field_and_never_syncs_as_a_collection() {
        let repo = new_repository();
        insert_book(&repo, "b1", "/b1.epub");
        add_book_to_collection(&repo, "b1", FAVORITES_COLLECTION_ID, Some("2026-12-01T00:00:00Z"))
            .unwrap();
        let stamp: Option<String> = repo
            .connection
            .query_row("SELECT favorite_updated_at FROM books WHERE id = 'b1'", [], |r| r.get(0))
            .unwrap();
        assert!(stamp.is_some());
        assert!(list_collection_memberships(&repo).unwrap().is_empty());
    }
}
