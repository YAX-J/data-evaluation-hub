package com.hub.controlplane.mapper.credential;

import com.hub.core.bo.credential.CredentialRow;
import com.hub.core.bo.credential.EncryptedSecret;
import com.hub.core.enums.CredentialKind;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.ManagedStatus;
import com.hub.core.exception.HubException;
import com.hub.core.vo.credential.CredentialVO;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 只访问控制面拥有的凭证表，列表不读取秘密列。 */
@Repository
@Profile("middleware")
@RequiredArgsConstructor
public class CredentialMapper {

    /** 安全元数据投影。 */
    private static final String META =
            "id,name,description,kind,status,revision,created_at,updated_at";

    /** 本服务数据源。 */
    private final JdbcTemplate jdbc;

    /**
     * 查询项目元数据页。
     *
     * @param project 项目。
     * @param query 名称子串。
     * @param limit 页大小。
     * @param offset 偏移。
     * @return 固定掩码的元数据。
     */
    public List<CredentialVO> list(
            String project,
            String query,
            int limit,
            long offset) {
        return jdbc.query(
                "SELECT "
                        + META
                        + """

                            FROM project_credentials
                            WHERE project_id=?
                            AND position(lower(?) in lower(name))>0
                            ORDER BY created_at DESC,id
                            LIMIT ?
                            OFFSET ?\
                            """,
                this::metadata,
                project,
                query,
                limit,
                offset);
    }

    /**
     * 统计项目结果数。
     *
     * @param project 项目。
     * @param query 名称子串。
     * @return 结果数。
     */
    public long count(String project, String query) {
        return jdbc.queryForObject(
                """
                    SELECT count(*)
                    FROM project_credentials
                    WHERE project_id=?
                    AND position(lower(?) in lower(name))>0\
                    """,
                Long.class,
                project,
                query);
    }

    /**
     * 项目条件限定的锁定读取，跨项目引用一律找不到。
     *
     * @param project 项目。
     * @param id 引用。
     * @return 密文内部载体。
     */
    public CredentialRow find(String project, String id) {
        return jdbc
                .query(
                        "SELECT * FROM project_credentials WHERE project_id=? AND id=? FOR UPDATE",
                        (rs, rowIndex) ->
                                new CredentialRow(
                                        metadata(rs, rowIndex),
                                        new EncryptedSecret(
                                                rs.getString("key_id"),
                                                rs.getBytes("iv"),
                                                rs.getBytes("ciphertext"))),
                        project,
                        id)
                .stream()
                .findFirst()
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "凭证引用不存在"));
    }

    /**
     * 插入已加密秘密，不接受明文参数。
     *
     * @param project 项目。
     * @param id 引用。
     * @param name 凭证名称。
     * @param description 说明。
     * @param kind 秘密类型。
     * @param encrypted 认证密文。
     */
    public void insert(
            String project,
            String id,
            String name,
            String description,
            CredentialKind kind,
            EncryptedSecret encrypted) {
        jdbc.update(
                """
                    INSERT INTO project_credentials(id,project_id,name,description,kind,
                    status,key_id,iv,ciphertext)
                    VALUES (?,?,?,?,?,'ACTIVE',?,?,?)\
                    """,
                id,
                project,
                name,
                description,
                kind.name(),
                encrypted.getKeyId(),
                encrypted.getIv(),
                encrypted.getCiphertext());
    }

    /**
     * 在业务已锁定行后更新元数据和认证密文。
     *
     * @param project 项目。
     * @param row 更新内容。
     */
    public void update(String project, CredentialRow row) {
        var metadata = row.getMetadata();
        var encrypted = row.getEncrypted();
        int changed =
                jdbc.update(
                        """
                            UPDATE project_credentials
                            SET name=?,description=?,kind=?,status=?,revision=revision+1,key_id=?,
                            iv=?,ciphertext=?,updated_at=now()
                            WHERE project_id=?
                            AND id=?
                            AND revision=?\
                            """,
                        metadata.getName(),
                        metadata.getDescription(),
                        metadata.getKind().name(),
                        metadata.getStatus().name(),
                        encrypted.getKeyId(),
                        encrypted.getIv(),
                        encrypted.getCiphertext(),
                        project,
                        metadata.getId(),
                        metadata.getRevision());

        if (changed != 1) {
            throw new HubException(ErrorCode.CONFLICT, "凭证已被修改，请刷新后重试");
        }
    }

    /**
     * 从安全投影恢复视图。
     *
     * @param rs 当前行。
     * @param index 行号。
     * @return 固定掩码元数据。
     * @throws SQLException 读取失败。
     */
    private CredentialVO metadata(ResultSet rs, int index) throws SQLException {
        return new CredentialVO(
                rs.getString("id"),
                rs.getString("name"),
                rs.getString("description"),
                CredentialKind.valueOf(rs.getString("kind")),
                ManagedStatus.valueOf(rs.getString("status")),
                rs.getLong("revision"),
                "********",
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class));
    }
}
