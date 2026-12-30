package cn.itence.geo.agent;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

/** 智能体目录存取：同项目内名称唯一，按分类与名称检索。 */
@Component
public class AgentRepository {

    private final JdbcTemplate jdbc;

    public AgentRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(AgentDefinition agent) {
        jdbc.update("INSERT INTO agent_definition (id, tenant_id, project_id, name, category, description, "
                        + "system_prompt, knowledge_base_ids, status, created_by, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                agent.id(), agent.tenantId(), agent.projectId(), agent.name(), agent.category(), agent.description(),
                agent.systemPrompt(), agent.knowledgeBaseIds(), agent.status(), agent.createdBy(),
                Timestamp.from(agent.createdAt()), Timestamp.from(agent.createdAt()));
    }

    public Optional<AgentDefinition> find(String id) {
        return jdbc.query(sql() + " WHERE id = ?", mapper(), id).stream().findFirst();
    }

    public List<AgentDefinition> list(String tenantId, String projectId, String category, String keyword,
                                       String status) {
        StringBuilder query = new StringBuilder(sql()).append(" WHERE tenant_id = ? AND project_id = ?");
        List<Object> args = new ArrayList<>(List.of(tenantId, projectId));
        if (category != null) {
            query.append(" AND category = ?");
            args.add(category);
        }
        if (status != null) {
            query.append(" AND status = ?");
            args.add(status);
        }
        if (keyword != null) {
            query.append(" AND name LIKE ?");
            args.add("%" + keyword + "%");
        }
        query.append(" ORDER BY category, name");
        return jdbc.query(query.toString(), mapper(), args.toArray());
    }

    public List<String> listCategories(String tenantId, String projectId) {
        // 不按状态过滤：切到「含已归档」时分类下拉仍要能看到归档项的分类
        return jdbc.query("SELECT DISTINCT category FROM agent_definition WHERE tenant_id = ? AND project_id = ? "
                + "ORDER BY category", (rs, rowNum) -> rs.getString(1), tenantId, projectId);
    }

    public void update(AgentDefinition agent) {
        jdbc.update("UPDATE agent_definition SET name = ?, category = ?, description = ?, system_prompt = ?, "
                        + "knowledge_base_ids = ?, status = ?, updated_at = ? WHERE id = ?",
                agent.name(), agent.category(), agent.description(), agent.systemPrompt(),
                agent.knowledgeBaseIds(), agent.status(), Timestamp.from(Instant.now()), agent.id());
    }

    private String sql() {
        return "SELECT id, tenant_id, project_id, name, category, description, system_prompt, knowledge_base_ids, "
                + "status, created_by, created_at, updated_at FROM agent_definition";
    }

    private RowMapper<AgentDefinition> mapper() {
        return (rs, rowNum) -> new AgentDefinition(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8),
                rs.getString(9), rs.getString(10), rs.getTimestamp(11).toInstant(),
                rs.getTimestamp(12) == null ? null : rs.getTimestamp(12).toInstant());
    }
}
