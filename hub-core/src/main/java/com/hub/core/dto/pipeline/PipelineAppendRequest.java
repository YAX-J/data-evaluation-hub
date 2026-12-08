package com.hub.core.dto.pipeline;

import com.hub.core.bo.dataset.DatasetSampleIndex;
import com.hub.core.bo.dataset.DatasetShard;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/** 流水线将实际 Parquet 输出追加到控制面草稿的受保护协议。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PipelineAppendRequest {

    /** 当前随机租约。 */
    @NotBlank
    @ToString.Exclude
    private String leaseToken;

    /** 流水线实际上传的 Parquet 分片及精确对象版本。 */
    @Valid
    @NotNull
    private DatasetShard shard;

    /** 至多一千条真实样本目录，控制面读取分片后核对。 */
    @Valid
    @NotNull
    @Size(min = 1, max = 1000)
    private List<DatasetSampleIndex> samples;

    /** 经可信执行器签发的精确分片证明，无自动覆盖资格时为空。 */
    @Pattern(regexp = "[a-f0-9]{64}")
    @ToString.Exclude
    private String privacyProof;
}
