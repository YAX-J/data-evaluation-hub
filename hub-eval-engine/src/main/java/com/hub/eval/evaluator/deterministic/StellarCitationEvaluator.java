package com.hub.eval.evaluator.deterministic;

import org.springframework.stereotype.Component;

/** 保留历史星笺指标标识和默认字段约定。 */
@Component
public final class StellarCitationEvaluator extends GroundedCitationEvaluator {

    /** {@inheritDoc} */
    @Override
    public String id() {
        return "hub.metric.stellar-citation";
    }
}
