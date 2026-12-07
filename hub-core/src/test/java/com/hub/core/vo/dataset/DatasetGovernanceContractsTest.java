package com.hub.core.vo.dataset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.dto.dataset.DatasetReferenceRequest;
import com.hub.core.dto.dataset.SharingDecisionRequest;
import com.hub.core.dto.dataset.SharingRequest;
import jakarta.validation.Validation;
import java.util.ArrayList;
import java.util.List;
import org.hibernate.validator.messageinterpolation.ParameterMessageInterpolator;
import org.junit.jupiter.api.Test;

/** D3 传输契约验证，业务审批和相似度不放入 core。 */
class DatasetGovernanceContractsTest {

    /** 共享请求拒绝空值、超长和非法可见性，审批必须明确给出结论与依据。 */
    @Test
    void rejectsMissingAndInvalidSharingInputs() {
        try (var factory =
                Validation.byDefaultProvider()
                        .configure()
                        .messageInterpolator(new ParameterMessageInterpolator())
                        .buildValidatorFactory()) {
            var validator = factory.getValidator();
            assertFalse(validator.validate(new SharingRequest(null, "PRIVATE", " ")).isEmpty());
            assertFalse(
                    validator
                            .validate(new SharingRequest("v", "PUBLIC", "x".repeat(1001)))
                            .isEmpty());
            assertFalse(validator.validate(new SharingDecisionRequest(null, "")).isEmpty());
            assertFalse(validator.validate(new DatasetReferenceRequest("", "d", null)).isEmpty());
            assertTrue(validator.validate(new SharingRequest("v", "SHARED", "真实审核依据")).isEmpty());
        }
    }

    /** 图谱防御性复制节点与边，不向调用方暴露可变内部集合。 */
    @Test
    void protectsGraphCollectionsAndRestoresJson() throws Exception {
        var nodes = new ArrayList<>(List.of(new LineageNodeVO("v", "版本", "VERSION")));
        var graph = new LineageGraphVO(nodes, List.of());
        nodes.clear();
        assertEquals(1, graph.getNodes().size());
        assertThrows(UnsupportedOperationException.class, () -> graph.getNodes().clear());
        assertThrows(NullPointerException.class, () -> new LineageGraphVO(null, List.of()));
        var mapper = new ObjectMapper();
        assertEquals(
                graph, mapper.readValue(mapper.writeValueAsBytes(graph), LineageGraphVO.class));
    }
}
