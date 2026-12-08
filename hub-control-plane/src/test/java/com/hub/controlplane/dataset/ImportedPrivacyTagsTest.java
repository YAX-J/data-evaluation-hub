package com.hub.controlplane.dataset;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.hub.controlplane.converter.dataset.DatasetSampleConverter;
import com.hub.core.dto.dataset.DatasetImportRequest;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 验证外部导入标签与控制面精确对象内的系统标签分离。 */
class ImportedPrivacyTagsTest {

    /** 外部样本清除四类隐私标记，保留普通标签和正文。 */
    @Test
    void stripsReservedTagsOnlyFromExternalImports() {
        var converter = new DatasetSampleConverter();
        var tags = List.of("piiChecked=true", "redactedCount=0", "redactedTypes=TEST", "redactedFields=input", "topic");
        Map<String, Object> raw = Map.of("payload", Map.of("text", "example"), "tags", tags);
        var options = DatasetImportRequest.builder().split(DataSplit.EVAL).build();

        assertEquals(List.of("topic"), converter.convert(raw, options, Modality.TEXT, 0).getTags());
        assertEquals(tags, converter.convertStored(raw, options, Modality.TEXT, 0).getTags());
    }
}
