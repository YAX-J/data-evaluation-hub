package com.hub.pipeline.contract;

import com.hub.core.contract.DataContract;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.spi.DataContractMapper;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;

/** 声明式字段映射服务，执行目标唯一性校验、JSON Pointer 提取及必填检查。 */
@Service
@Validated
public class DataContractService implements DataContractMapper {

    /**
     * 按映射契约提取标准字段，拒绝重复目标和缺失的必填值。
     *
     * @param contract 声明来源路径、标准字段及必填属性的映射契约。
     * @param payload 待复制、规范化或提取的 JSON 载荷。
     * @return 深层不可修改的标准字段结果。
     * @throws com.hub.core.exception.HubException 输入或业务规则不满足要求时抛出。
     */
    @Override
    public Map<String, Object> extract(DataContract contract, Map<String, Object> payload) {
        if (contract == null) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "contract is required");
        }

        Map<String, Object> snapshot = CanonicalJson.snapshot(payload);
        // 先检查规则目标唯一性，使配置错误独立于样本内容暴露。
        var targets = new HashSet<String>();
        for (var mapping : contract.getFieldMappings()) {
            if (!targets.add(mapping.getTargetField())) {
                throw new HubException(
                        ErrorCode.INVALID_FIELD_MAPPING, "Duplicate target field mapping");
            }
        }
        var result = new LinkedHashMap<String, Object>();
        for (var mapping : contract.getFieldMappings()) {
            Object value = read(snapshot, mapping.getSourcePath());

            if (value == null && mapping.isRequired()) {
                throw new HubException(
                        ErrorCode.REQUIRED_FIELD_MISSING,
                        "Required canonical field is missing: " + mapping.getTargetField());
            }
            if (value != null) {
                result.put(mapping.getTargetField(), value);
            }
        }

        return CanonicalJson.snapshot(result);
    }

    /**
     * 按 JSON Pointer 读取嵌套对象或数组，缺失路径及无效数组下标视为无值。
     *
     * @param payload 待复制、规范化或提取的 JSON 载荷。
     * @param path 使用 JSON Pointer 表达的读取路径。
     * @return 路径对应的值；缺失或无法访问时为空。
     */
    private Object read(Map<String, Object> payload, String path) {
        Object current = payload;

        if (path.isEmpty()) {
            return current;
        }
        for (String encoded : path.substring(1).split("/", -1)) {
            // 先解码 ~1 再解码 ~0，避免把 ~01 进行二次解码。
            String token = encoded.replace("~1", "/").replace("~0", "~");

            if (current instanceof Map<?, ?> map) {
                current = map.get(token);
            } else if (current instanceof List<?> list && token.matches("0|[1-9][0-9]*")) {
                try {
                    int index = Integer.parseInt(token);
                    current = index < list.size() ? list.get(index) : null;
                } catch (NumberFormatException exception) {
                    current = null;
                }
            } else {
                current = null;
            }
            if (current == null) {
                break;
            }
        }

        return current;
    }
}
