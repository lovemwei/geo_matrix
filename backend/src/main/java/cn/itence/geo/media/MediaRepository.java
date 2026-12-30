package cn.itence.geo.media;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

/** 素材与分组存取。列表按项目、状态、分组过滤，索引以 (tenant, project, status, created_at) 起头。 */
@Component
public class MediaRepository {

    private final JdbcTemplate jdbc;

    public MediaRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insertAsset(MediaAsset asset) {
        jdbc.update("INSERT INTO media_asset (id, tenant_id, project_id, group_id, source, original_name, "
                        + "object_key, content_type, size_bytes, width, height, duration_ms, checksum, status, "
                        + "created_by, created_at, updated_at, completed_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                asset.id(), asset.tenantId(), asset.projectId(), asset.groupId(), asset.source(),
                asset.originalName(), asset.objectKey(), asset.contentType(), asset.sizeBytes(),
                asset.width(), asset.height(), asset.durationMs(), asset.checksum(), asset.status(), asset.createdBy(),
                Timestamp.from(asset.createdAt()),
                asset.updatedAt() == null ? null : Timestamp.from(asset.updatedAt()),
                asset.completedAt() == null ? null : Timestamp.from(asset.completedAt()));
    }

    public Optional<MediaAsset> findAsset(String assetId) {
        List<MediaAsset> rows = jdbc.query(selectAsset() + " WHERE id = ?", assetMapper(), assetId);
        return rows.stream().findFirst();
    }

    public boolean lockReadyAsset(String tenantId, String projectId, String assetId) {
        return !jdbc.queryForList("SELECT id FROM media_asset WHERE id = ? AND tenant_id = ? AND project_id = ? "
                        + "AND status = 'READY' FOR UPDATE",
                String.class, assetId, tenantId, projectId).isEmpty();
    }

    /** 组稿等内部场景需要整组素材，不受接口分页上限约束。 */
    public List<MediaAsset> listAssets(String tenantId, String projectId, String status,
                                       String groupId, String source) {
        return listAssets(tenantId, projectId, status, groupId, source, null, null, Integer.MAX_VALUE);
    }

    /** 游标分页：按 (created_at, id) 倒序，before 为空表示第一页；name 为文件名包含匹配。 */
    public List<MediaAsset> listAssets(String tenantId, String projectId, String status,
                                       String groupId, String source, String name, MediaAsset before, int limit) {
        StringBuilder sql = new StringBuilder(selectAsset()).append(" WHERE tenant_id = ? AND project_id = ?");
        List<Object> args = new ArrayList<>(List.of(tenantId, projectId));
        if (status != null) {
            sql.append(" AND status = ?");
            args.add(status);
        }
        if (groupId != null) {
            sql.append(" AND group_id = ?");
            args.add(groupId);
        }
        if (source != null) {
            sql.append(" AND source = ?");
            args.add(source);
        }
        if (name != null) {
            // LOCATE 不做通配符解释，用户输入的 % 和 _ 按普通字符匹配
            sql.append(" AND LOCATE(?, original_name) > 0");
            args.add(name);
        }
        if (before != null) {
            sql.append(" AND (created_at < ? OR (created_at = ? AND id < ?))");
            Timestamp createdAt = Timestamp.from(before.createdAt());
            args.addAll(List.of(createdAt, createdAt, before.id()));
        }
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), assetMapper(), args.toArray());
    }

    /** 视频入库后写入时长与分辨率；图片不做处理。 */
    public void updateVideoMetadata(String assetId, long durationMs, int width, int height) {
        jdbc.update("UPDATE media_asset SET duration_ms = ?, width = ?, height = ?, updated_at = ? WHERE id = ?",
                durationMs, width, height, Timestamp.from(Instant.now()), assetId);
    }

    public void markReady(String assetId, long sizeBytes, String contentType, String checksum, Instant completedAt) {
        jdbc.update("UPDATE media_asset SET status = 'READY', size_bytes = ?, content_type = ?, checksum = ?, "
                        + "completed_at = ?, updated_at = ? WHERE id = ? AND status = 'PENDING'",
                sizeBytes, contentType, checksum, Timestamp.from(completedAt), Timestamp.from(completedAt), assetId);
    }

    public void updateGroupAndStatus(String assetId, String groupId, String status, boolean clearGroup) {
        Instant now = Instant.now();
        if (clearGroup) {
            jdbc.update("UPDATE media_asset SET group_id = NULL, status = ?, updated_at = ? WHERE id = ?",
                    status, Timestamp.from(now), assetId);
            return;
        }
        jdbc.update("UPDATE media_asset SET group_id = COALESCE(?, group_id), status = ?, updated_at = ? WHERE id = ?",
                groupId, status, Timestamp.from(now), assetId);
    }

    public record VariantRow(String id, String assetId, String kind, String objectKey, String contentType,
                              Integer width, Integer height, Long sizeBytes, String status, String error,
                              Instant createdAt) {
    }

    /** 排队时给派生行占位：已有同类型派生（无论是 READY 还是 FAILED）保持原值，重算期间旧结果继续可读。 */
    public void ensureVariantPending(MediaAsset asset, String kind, String objectKey, Instant now) {
        try {
            jdbc.update("INSERT INTO media_variant (id, tenant_id, project_id, asset_id, kind, object_key, status, "
                            + "created_at) SELECT ?, ?, ?, ?, ?, ?, 'PENDING', ? FROM DUAL "
                            + "WHERE NOT EXISTS (SELECT 1 FROM media_variant WHERE asset_id = ? AND kind = ?)",
                    UUID.randomUUID().toString(), asset.tenantId(), asset.projectId(), asset.id(), kind,
                    objectKey, Timestamp.from(now), asset.id(), kind);
        } catch (DuplicateKeyException duplicate) {
            // 并发排队由唯一键兜底，保留已有派生
        }
    }

    /** 派生结果落库：同素材同类型覆盖写，重复处理不会产生多条。 */
    public void upsertVariant(VariantRow row) {
        jdbc.update("INSERT INTO media_variant (id, tenant_id, project_id, asset_id, kind, object_key, content_type, "
                        + "width, height, size_bytes, status, error, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                        + "ON DUPLICATE KEY UPDATE object_key = VALUES(object_key), content_type = VALUES(content_type), "
                        + "width = VALUES(width), height = VALUES(height), size_bytes = VALUES(size_bytes), "
                        + "status = VALUES(status), error = VALUES(error), created_at = VALUES(created_at)",
                row.id(), tenantIdOf(row.assetId()), projectIdOf(row.assetId()), row.assetId(), row.kind(),
                row.objectKey(), row.contentType(), row.width(), row.height(), row.sizeBytes(), row.status(),
                row.error(), Timestamp.from(row.createdAt()));
    }

    private String tenantIdOf(String assetId) {
        return jdbc.queryForObject("SELECT tenant_id FROM media_asset WHERE id = ?", String.class, assetId);
    }

    private String projectIdOf(String assetId) {
        return jdbc.queryForObject("SELECT project_id FROM media_asset WHERE id = ?", String.class, assetId);
    }

    public java.util.Optional<VariantRow> findVariant(String assetId, String kind) {
        List<VariantRow> rows = jdbc.query(variantSql() + " WHERE asset_id = ? AND kind = ?", variantMapper(),
                assetId, kind);
        return rows.stream().findFirst();
    }

    public List<VariantRow> listVariants(String assetId) {
        return jdbc.query(variantSql() + " WHERE asset_id = ? ORDER BY kind", variantMapper(), assetId);
    }

    private String variantSql() {
        return "SELECT id, asset_id, kind, object_key, content_type, width, height, size_bytes, status, error, "
                + "created_at FROM media_variant";
    }

    private RowMapper<VariantRow> variantMapper() {
        return (rs, rowNum) -> new VariantRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getObject(6, Integer.class), rs.getObject(7, Integer.class),
                rs.getObject(8, Long.class), rs.getString(9), rs.getString(10),
                rs.getTimestamp(11).toInstant());
    }

    public java.util.Optional<MediaGroup> findGroupByName(String projectId, String name) {
        List<MediaGroup> rows = jdbc.query(
                "SELECT id, tenant_id, project_id, name, created_at FROM media_group "
                        + "WHERE project_id = ? AND name = ?",
                groupMapper(), projectId, name);
        return rows.stream().findFirst();
    }

    /** AI 生成的素材：直接以 READY 入库，并记录子任务与序号。 */
    public void insertGenerated(String id, String tenantId, String projectId, String groupId, String originalName,
                                String objectKey, String contentType, long sizeBytes, Integer width,
                                Integer height, String checksum, String createdBy, java.time.Instant createdAt,
                                String jobId, int outputNo) {
        insertGeneratedAsset(id, tenantId, projectId, groupId, "AI", originalName, objectKey, contentType,
                sizeBytes, width, height, checksum, createdBy, createdAt, jobId, outputNo);
    }

    /** 模板渲染等本机生成的素材：来源单独标记，便于按来源筛选与追溯。 */
    public void insertGeneratedAsset(String id, String tenantId, String projectId, String groupId, String source,
                                     String originalName, String objectKey, String contentType, long sizeBytes,
                                     Integer width, Integer height, String checksum, String createdBy,
                                     java.time.Instant createdAt, String jobId, int outputNo) {
        jdbc.update("INSERT INTO media_asset (id, tenant_id, project_id, group_id, source, original_name, "
                        + "object_key, content_type, size_bytes, width, height, checksum, status, created_by, "
                        + "created_at, updated_at, completed_at, creation_job_id, output_no) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'READY', ?, ?, ?, ?, ?, ?)",
                id, tenantId, projectId, groupId, source, originalName, objectKey, contentType, sizeBytes, width,
                height, checksum, createdBy, java.sql.Timestamp.from(createdAt), java.sql.Timestamp.from(createdAt),
                java.sql.Timestamp.from(createdAt), jobId, outputNo);
    }

    /** 按来源任务读生成产物：智能制图与图片创作都用任务号 + 序号定位成品。 */
    public record GeneratedOutput(String id, String originalName, Integer width, Integer height, int outputNo,
                                  java.time.Instant createdAt) {
    }

    public List<GeneratedOutput> listGeneratedByJob(String jobId) {
        return jdbc.query("SELECT id, original_name, width, height, output_no, created_at FROM media_asset "
                        + "WHERE creation_job_id = ? ORDER BY output_no",
                (rs, rowNum) -> new GeneratedOutput(rs.getString(1), rs.getString(2),
                        rs.getObject(3, Integer.class), rs.getObject(4, Integer.class), rs.getInt(5),
                        rs.getTimestamp(6).toInstant()), jobId);
    }

    public List<Integer> generatedOutputNumbers(String jobId) {
        return jdbc.query("SELECT output_no FROM media_asset WHERE creation_job_id = ? ORDER BY output_no",
                (rs, rowNum) -> rs.getInt(1), jobId);
    }

    public void insertGroup(MediaGroup group) {
        jdbc.update("INSERT INTO media_group (id, tenant_id, project_id, name, created_at) VALUES (?, ?, ?, ?, ?)",
                group.id(), group.tenantId(), group.projectId(), group.name(), Timestamp.from(group.createdAt()));
    }

    public Optional<MediaGroup> findGroup(String groupId) {
        List<MediaGroup> rows = jdbc.query(
                "SELECT id, tenant_id, project_id, name, created_at FROM media_group WHERE id = ?",
                groupMapper(), groupId);
        return rows.stream().findFirst();
    }

    public List<MediaGroup> listGroups(String tenantId, String projectId) {
        return jdbc.query("SELECT id, tenant_id, project_id, name, created_at FROM media_group "
                        + "WHERE tenant_id = ? AND project_id = ? ORDER BY created_at",
                groupMapper(), tenantId, projectId);
    }

    private String selectAsset() {
        return "SELECT id, tenant_id, project_id, group_id, source, original_name, object_key, content_type, "
                + "size_bytes, width, height, checksum, status, created_by, created_at, updated_at, completed_at, "
                + "duration_ms FROM media_asset";
    }

    private RowMapper<MediaAsset> assetMapper() {
        return (rs, rowNum) -> new MediaAsset(
                rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getString(6), rs.getString(7), rs.getString(8), rs.getLong(9),
                rs.getObject(10, Integer.class), rs.getObject(11, Integer.class),
                rs.getObject(18, Long.class), rs.getString(12),
                rs.getString(13), rs.getString(14), rs.getTimestamp(15).toInstant(),
                rs.getTimestamp(16) == null ? null : rs.getTimestamp(16).toInstant(),
                rs.getTimestamp(17) == null ? null : rs.getTimestamp(17).toInstant());
    }

    private RowMapper<MediaGroup> groupMapper() {
        return (rs, rowNum) -> new MediaGroup(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getTimestamp(5).toInstant());
    }
}
