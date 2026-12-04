package com.hub.core.spi;

import com.hub.core.contract.DataContract;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.Map;

/** 字段映射执行接口规范，业务模块负责实现路径读取、必填检查和输出组装。 */
public interface DataContractMapper {

    /**
     * 按映射契约提取标准字段，拒绝重复目标和缺失的必填值。
     *
     * @param contract 声明来源路径、标准字段及必填属性的映射契约。
     * @param payload 待复制、规范化或提取的 JSON 载荷。
     * @return 深层不可修改的标准字段结果。
     * @throws com.hub.core.exception.HubException 输入或业务规则不满足要求时抛出。
     */
    Map<String, Object> extract(
            @NotNull @Valid DataContract contract,
            @NotNull Map<String, Object> payload);
}
