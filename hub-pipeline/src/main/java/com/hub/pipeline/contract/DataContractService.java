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

@Service
@Validated
public class DataContractService implements DataContractMapper {
    @Override
    public Map<String, Object> extract(DataContract contract, Map<String, Object> payload) {
        if (contract == null) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "contract is required");
        }
        Map<String, Object> snapshot = CanonicalJson.snapshot(payload);
        var targets = new HashSet<String>();
        for (var mapping : contract.getFieldMappings()) {
            if (!targets.add(mapping.getTargetField())) {
                throw new HubException(ErrorCode.INVALID_FIELD_MAPPING, "Duplicate target field mapping");
            }
        }
        var result = new LinkedHashMap<String, Object>();
        for (var mapping : contract.getFieldMappings()) {
            Object value = read(snapshot, mapping.getSourcePath());
            if (value == null && mapping.isRequired()) {
                throw new HubException(ErrorCode.REQUIRED_FIELD_MISSING,
                        "Required canonical field is missing: " + mapping.getTargetField());
            }
            if (value != null) {
                result.put(mapping.getTargetField(), value);
            }
        }
        return CanonicalJson.snapshot(result);
    }

    private Object read(Map<String, Object> payload, String path) {
        Object current = payload;
        if (path.isEmpty()) {
            return current;
        }
        for (String encoded : path.substring(1).split("/", -1)) {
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
