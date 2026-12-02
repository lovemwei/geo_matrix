package cn.itence.geo.content;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

/** 稿件、版本与审核记录存取。 */
@Component
public class ContentRepository {

    private final JdbcTemplate jdbc;

    public ContentRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insertDraft(ContentDraft draft) {
        jdbc.update("INSERT INTO content_draft (id, tenant_id, project_id, title, current_revision, "
                        + "approved_revision, status, created_by, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                draft.id(), draft.tenantId(), draft.projectId(), draft.title(), draft.currentRevision(),
                draft.approvedRevision(), draft.status(), draft.createdBy(), Timestamp.from(draft.createdAt()),
                draft.updatedAt() == null ? null : Timestamp.from(draft.updatedAt()));
    }

    public Optional<ContentDraft> findDraft(String draftId) {
        List<ContentDraft> rows = jdbc.query(draftSql() + " WHERE id = ?", draftMapper(), draftId);
        return rows.stream().findFirst();
    }

    public Optional<ContentDraft> lockDraft(String tenantId, String projectId, String draftId) {
        return jdbc.query(draftSql() + " WHERE id = ? AND tenant_id = ? AND project_id = ? FOR UPDATE",
                draftMapper(), draftId, tenantId, projectId).stream().findFirst();
    }

    public List<ContentDraft> listDrafts(String tenantId, String projectId, String status) {
        StringBuilder sql = new StringBuilder(draftSql()).append(" WHERE tenant_id = ? AND project_id = ?");
        List<Object> args = new ArrayList<>(List.of(tenantId, projectId));
        if (status != null) {
            sql.append(" AND status = ?");
            args.add(status);
        }
        sql.append(" ORDER BY created_at DESC LIMIT 200");
        return jdbc.query(sql.toString(), draftMapper(), args.toArray());
    }

    public void updateDraft(String draftId, String title, int currentRevision, Integer approvedRevision,
                            String status) {
        jdbc.update("UPDATE content_draft SET title = ?, current_revision = ?, approved_revision = ?, status = ?, "
                        + "updated_at = ? WHERE id = ?",
                title, currentRevision, approvedRevision, status, Timestamp.from(Instant.now()), draftId);
    }

    public void insertRevision(String id, String draftId, String tenantId, String projectId, int versionNo,
                               String title, String topicsJson, String description, String mediaIdsJson,
                               String promotionArea, String contentHash, String createdBy, Instant createdAt) {
        jdbc.update("INSERT INTO content_revision (id, draft_id, tenant_id, project_id, version_no, title, topics, "
                        + "description, media_ids, promotion_area, content_hash, created_by, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, draftId, tenantId, projectId, versionNo, title, topicsJson, description, mediaIdsJson,
                promotionArea, contentHash, createdBy, Timestamp.from(createdAt));
    }

    public Optional<ContentRevisionRow> findRevision(String revisionId) {
        List<ContentRevisionRow> rows = jdbc.query(revisionSql() + " WHERE id = ?", revisionMapper(), revisionId);
        return rows.stream().findFirst();
    }

    public Optional<ContentRevisionRow> findRevision(String draftId, int versionNo) {
        List<ContentRevisionRow> rows = jdbc.query(revisionSql() + " WHERE draft_id = ? AND version_no = ?",
                revisionMapper(), draftId, versionNo);
        return rows.stream().findFirst();
    }

    public Optional<ContentRevisionRow> findRevision(String tenantId, String projectId, String revisionId) {
        return jdbc.query(revisionSql() + " WHERE id = ? AND tenant_id = ? AND project_id = ?",
                revisionMapper(), revisionId, tenantId, projectId).stream().findFirst();
    }

    public List<ContentRevisionRow> listRevisions(String draftId) {
        return jdbc.query(revisionSql() + " WHERE draft_id = ? ORDER BY version_no DESC", revisionMapper(), draftId);
    }

    public void insertReview(String id, String draftId, String revisionId, String tenantId, String projectId,
                             String decision, String reason, String reviewerId) {
        jdbc.update("INSERT INTO content_review (id, draft_id, revision_id, tenant_id, project_id, decision, reason, "
                        + "reviewer_id, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, draftId, revisionId, tenantId, projectId, decision, reason, reviewerId,
                Timestamp.from(Instant.now()));
    }

    public List<ContentReview> listReviews(String draftId) {
        return jdbc.query("SELECT id, draft_id, revision_id, decision, reason, reviewer_id, created_at "
                        + "FROM content_review WHERE draft_id = ? ORDER BY created_at DESC",
                (rs, rowNum) -> new ContentReview(rs.getString(1), rs.getString(2), rs.getString(3), 0,
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getTimestamp(7).toInstant()),
                draftId);
    }

    /** 版本行：JSON 原文留给服务层解析，避免仓储依赖 Jackson。 */
    public record ContentRevisionRow(String id, String draftId, int versionNo, String title, String topicsJson,
                                     String description, String mediaIdsJson, String promotionArea,
                                     String contentHash, String createdBy, Instant createdAt) {
    }

    private String draftSql() {
        return "SELECT id, tenant_id, project_id, title, current_revision, approved_revision, status, created_by, "
                + "created_at, updated_at FROM content_draft";
    }

    private String revisionSql() {
        return "SELECT id, draft_id, version_no, title, topics, description, media_ids, promotion_area, "
                + "content_hash, created_by, created_at FROM content_revision";
    }

    private RowMapper<ContentDraft> draftMapper() {
        return (rs, rowNum) -> new ContentDraft(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getInt(5), rs.getObject(6, Integer.class), rs.getString(7), rs.getString(8),
                rs.getTimestamp(9).toInstant(),
                rs.getTimestamp(10) == null ? null : rs.getTimestamp(10).toInstant());
    }

    private RowMapper<ContentRevisionRow> revisionMapper() {
        return (rs, rowNum) -> new ContentRevisionRow(rs.getString(1), rs.getString(2), rs.getInt(3),
                rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8),
                rs.getString(9), rs.getString(10), rs.getTimestamp(11).toInstant());
    }
}
