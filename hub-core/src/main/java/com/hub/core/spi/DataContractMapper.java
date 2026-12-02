package com.hub.core.spi;

import com.hub.core.contract.DataContract;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.Map;

/** Execution contract for declarative field mappings; core supplies no implementation. */
public interface DataContractMapper {
    Map<String, Object> extract(@NotNull @Valid DataContract contract, @NotNull Map<String, Object> payload);
}
