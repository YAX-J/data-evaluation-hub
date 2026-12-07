package com.hub.controlplane.entity.credential;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/** 数据库凭证实体，密文列默认不查询且不进入 toString。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName(value = "project_credentials", autoResultMap = true)
public class CredentialEntity {

    /** 业务生成的凭证引用。 */
    @TableId(value = "id", type = IdType.INPUT)
    private String id;

    /** 所属项目。 */
    private String projectId;

    /** 凭证名称。 */
    private String name;

    /** 凭证说明。 */
    private String description;

    /** 凭证类型名称。 */
    private String kind;

    /** 活动或停用状态名称。 */
    private String status;

    /** 期望修订号。 */
    private long revision;

    /** 用于密文认证的密钥版本标识。 */
    private String keyId;

    /** 随机 IV，仅密文内部查询读取。 */
    @TableField(value = "iv", select = false)
    @ToString.Exclude
    private byte[] iv;

    /** 认证密文，禁止默认查询和日志输出。 */
    @TableField(value = "ciphertext", select = false)
    @ToString.Exclude
    private byte[] ciphertext;

    /** 创建时间。 */
    private OffsetDateTime createdAt;

    /** 更新时间。 */
    private OffsetDateTime updatedAt;
}
